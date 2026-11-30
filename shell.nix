# Compatibility shim for `nix-shell` (no flakes enabled).
# Equivalent to `nix develop`, just for people who haven't turned on
# the "flakes" experimental feature.
(import
  (fetchTarball "https://github.com/edolstra/flake-compat/archive/master.tar.gz")
  { src = ./.; }
).shellNix.default
