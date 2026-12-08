#!/usr/bin/env python3
"""Recompress PNGs, JPEGs and static WebPs losslessly in an unsigned APK.

The caller must subsequently zipalign and sign the APK. Requires Python 3 and zip.
"""
import collections
import io
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import zipfile
import zlib

try:
    from PIL import Image, features
except ImportError:
    sys.exit("Lossless image optimization requires Pillow; run inside nix develop")

Image.MAX_IMAGE_PIXELS = 32_000_000

SIGNATURE = b'\x89PNG\r\n\x1a\n'
MAX_FILE = 16 * 1024 * 1024
MAX_RAW = 128 * 1024 * 1024
SAFE_NAME = re.compile(r'^(?:res|assets)/[A-Za-z0-9_./-]+\.(?:png|jpe?g|webp)$', re.IGNORECASE)
SKIP_CHUNKS = {b'acTL', b'fcTL', b'fdAT', b'npTc', b'npLb', b'npOl'}


def chunk(kind, data):
    return (struct.pack('>I', len(data)) + kind + data +
            struct.pack('>I', zlib.crc32(kind + data) & 0xffffffff))


def optimize_png(data):
    """Return a PNG with identical decompressed IDAT and unchanged other chunks."""
    if not data.startswith(SIGNATURE):
        return None
    pos, chunks, idats, state = 8, [], [], 0
    while pos < len(data):
        if pos + 12 > len(data):
            return None
        length = struct.unpack_from('>I', data, pos)[0]
        end = pos + length + 12
        if end > len(data):
            return None
        kind = data[pos + 4:pos + 8]
        payload = data[pos + 8:pos + 8 + length]
        crc = struct.unpack_from('>I', data, pos + 8 + length)[0]
        if (zlib.crc32(kind + payload) & 0xffffffff) != crc or kind in SKIP_CHUNKS:
            return None
        if kind == b'IDAT':
            if state == 2:
                return None
            state = 1
            idats.append(payload)
        elif state == 1:
            state = 2
        chunks.append((kind, data[pos:end]))
        pos = end
    if not chunks or chunks[0][0] != b'IHDR' or chunks[-1][0] != b'IEND' or not idats:
        return None
    try:
        dec = zlib.decompressobj()
        raw = dec.decompress(b''.join(idats), MAX_RAW + 1)
        if len(raw) > MAX_RAW or not dec.eof or dec.unused_data or dec.unconsumed_tail:
            return None
        new_idat = zlib.compress(raw, 9)
        if zlib.decompress(new_idat) != raw:
            return None
    except zlib.error:
        return None
    output = bytearray(SIGNATURE)
    emitted = False
    for kind, encoded in chunks:
        if kind == b'IDAT':
            if not emitted:
                output.extend(chunk(b'IDAT', new_idat))
                emitted = True
        else:
            output.extend(encoded)
    return bytes(output)



def webp_chunks(data):
    if len(data) < 12 or data[:4] != b'RIFF' or data[8:12] != b'WEBP':
        return None
    if struct.unpack_from('<I', data, 4)[0] + 8 != len(data):
        return None
    allowed = {b'VP8X', b'VP8 ', b'VP8L', b'ALPH'}
    pos = 12
    while pos < len(data):
        if pos + 8 > len(data):
            return None
        kind, length = data[pos:pos + 4], struct.unpack_from('<I', data, pos + 4)[0]
        if kind not in allowed:  # includes animation, ICC, EXIF, XMP and unknown chunks
            return None
        pos += 8 + length + (length & 1)
        if pos > len(data):
            return None
    return pos == len(data)


def pixels(data):
    with Image.open(io.BytesIO(data)) as image:
        if getattr(image, 'n_frames', 1) != 1 or image.width * image.height > 32_000_000:
            return None
        image.load()
        rgba = image.convert('RGBA')
        return (rgba.size, rgba.tobytes())


def optimize_webp(data):
    if not webp_chunks(data):
        return None
    try:
        with Image.open(io.BytesIO(data)) as image:
            if image.format != 'WEBP' or getattr(image, 'n_frames', 1) != 1:
                return None
            if image.width * image.height > 32_000_000:
                return None
            image.load()
            output = io.BytesIO()
            image.save(output, format='WEBP', lossless=True, quality=100, method=6, exact=True)
        candidate = output.getvalue()
        original_pixels = pixels(data)
        if not webp_chunks(candidate) or original_pixels is None or original_pixels != pixels(candidate):
            return None
        return candidate
    except (OSError, ValueError, SyntaxError, Image.DecompressionBombError):
        return None


def jpeg_metadata(data):
    """Extract all APP and COM markers, also between progressive scans."""
    if not data.startswith(b'\xff\xd8'):
        return None
    pos, markers, in_scan = 2, [], False
    while pos < len(data):
        if in_scan:
            pos = data.find(b'\xff', pos)
            if pos < 0:
                return None
        elif data[pos] != 0xff:
            return None
        start = pos
        while pos < len(data) and data[pos] == 0xff:
            pos += 1
        if pos >= len(data):
            return None
        marker = data[pos]
        pos += 1
        if in_scan and (marker == 0 or 0xd0 <= marker <= 0xd7):
            continue
        in_scan = False
        if marker == 0xd9:
            return markers if pos == len(data) else None
        if marker in (0x00, 0xd8) or 0xd0 <= marker <= 0xd7 or marker == 0x01:
            return None
        if pos + 2 > len(data):
            return None
        length = struct.unpack_from('>H', data, pos)[0]
        if length < 2 or pos + length > len(data):
            return None
        if 0xe0 <= marker <= 0xef or marker == 0xfe:
            markers.append(data[start:pos + length])
        pos += length
        if marker == 0xda:
            in_scan = True
    return None


def optimize_jpeg(data, tmpdir):
    metadata = jpeg_metadata(data)
    if metadata is None:
        return None
    source = tmpdir / 'jpeg-candidate.jpg'
    source.write_bytes(data)
    try:
        subprocess.run(['jpegoptim', '--quiet', '--strip-none', str(source)],
                       check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        result = source.read_bytes()
        original_pixels = pixels(data)
        if jpeg_metadata(result) != metadata or original_pixels is None or original_pixels != pixels(result):
            return None
        return result
    except (OSError, subprocess.CalledProcessError, ValueError, SyntaxError, Image.DecompressionBombError):
        return None


def deflated_size(data):
    enc = zlib.compressobj(9, zlib.DEFLATED, -15)
    return len(enc.compress(data)) + len(enc.flush())


def main():
    if len(sys.argv) != 2:
        sys.exit('usage: optimize-pngs-lossless.py <unsigned-apk>')
    apk_path = Path(sys.argv[1]).resolve()
    if not shutil.which('zip') or not shutil.which('jpegoptim'):
        sys.exit('Lossless image optimization requires zip and jpegoptim')
    if not features.check('webp'):
        sys.exit('Lossless image optimization requires Pillow with WebP support')
    with tempfile.TemporaryDirectory(prefix='.messengram-png-', dir=apk_path.parent) as tmp:
        tmpdir = Path(tmp)
        groups = {0: [], 8: []}
        expected = {}
        scanned = 0
        with zipfile.ZipFile(apk_path) as apk:
            counts = collections.Counter(i.filename for i in apk.infolist())
            for info in apk.infolist():
                name = info.filename
                if (counts[name] != 1 or not SAFE_NAME.fullmatch(name) or '/..' in name
                        or name.endswith('.9.png') or info.file_size > MAX_FILE
                        or info.compress_type not in groups):
                    continue
                scanned += 1
                original = apk.read(info)
                lower = name.lower()
                if lower.endswith('.png'):
                    candidate = optimize_png(original)
                elif lower.endswith('.webp'):
                    candidate = optimize_webp(original)
                else:
                    candidate = optimize_jpeg(original, tmpdir)
                if candidate is None or len(candidate) >= len(original):
                    continue
                predicted = len(candidate) if info.compress_type == 0 else deflated_size(candidate)
                if predicted >= info.compress_size:
                    continue
                dest = tmpdir / name
                dest.parent.mkdir(parents=True, exist_ok=True)
                dest.write_bytes(candidate)
                groups[info.compress_type].append(name)
                expected[name] = (info.compress_size, candidate)
        if not expected:
            print(f'    lossless images: scanned {scanned}; no smaller safe candidates')
            return
        work = tmpdir / 'optimized.apk'
        shutil.copyfile(apk_path, work)
        for method, names in groups.items():
            for start in range(0, len(names), 300):
                subprocess.run(['zip', '-q', '-X', '-0' if method == 0 else '-9',
                                str(work), *names[start:start + 300]], cwd=tmpdir, check=True)
        # Never publish a larger APK or a candidate that ZIP stored less efficiently.
        # Verify every replaced file and ensure unrelated ZIP entries remain present
        # with unchanged sizes, CRCs, and methods before the atomic replacement.
        with zipfile.ZipFile(apk_path) as old, zipfile.ZipFile(work) as new:
            before = old.infolist()
            after = new.infolist()
            if len(before) != len(after) or collections.Counter(x.filename for x in before) != collections.Counter(x.filename for x in after):
                sys.exit('Lossless image optimization: ZIP entry list changed; original retained')
            old_map = {x.filename: x for x in before}
            for item in after:
                if item.filename in expected:
                    original_size, wanted = expected[item.filename]
                    if item.compress_size >= original_size or new.read(item) != wanted:
                        sys.exit('Lossless image optimization: candidate verification failed; original retained')
                else:
                    prior = old_map[item.filename]
                    if (item.CRC, item.file_size, item.compress_size, item.compress_type) != (prior.CRC, prior.file_size, prior.compress_size, prior.compress_type):
                        sys.exit('Lossless image optimization: unrelated entry changed; original retained')
        if work.stat().st_size >= apk_path.stat().st_size:
            print('    lossless images: no net APK saving; original retained')
            return
        saved = apk_path.stat().st_size - work.stat().st_size
        os.replace(work, apk_path)
        print(f'    lossless images: optimized {len(expected)} of {scanned}; saved {saved / 1048576:.2f} MiB before signing')


if __name__ == '__main__':
    main()
