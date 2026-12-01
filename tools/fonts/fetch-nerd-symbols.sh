#!/bin/sh
# Fetches the terminal's symbol fallback font, Symbols Nerd Font Mono, from a pinned Nerd Fonts release,
# checks the download and the font against their SHA-256, and puts the font in app/src/main/res/font/.
# The font is checked in; run this only to check it or to move to another release (then update both sums).
set -eu
VERSION=v3.5.1
ARCHIVE_SHA256=01172f37db8543edb102e5cb5c64101c9f4686630804d49b419aa07b23a69996
FONT_SHA256=fe471e538392f51910faab985fa8e192a39dd3426125edd15b71b3680df0e749
URL="https://github.com/ryanoasis/nerd-fonts/releases/download/$VERSION/NerdFontsSymbolsOnly.tar.xz"
OUT="$(cd "$(dirname "$0")/../.." && pwd)/app/src/main/res/font/symbols_nerd_font_mono.ttf"

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
curl -fsSL -o "$work/symbols.tar.xz" "$URL"
echo "$ARCHIVE_SHA256  $work/symbols.tar.xz" | sha256sum -c -
tar -xJf "$work/symbols.tar.xz" -C "$work" SymbolsNerdFontMono-Regular.ttf
echo "$FONT_SHA256  $work/SymbolsNerdFontMono-Regular.ttf" | sha256sum -c -
cp "$work/SymbolsNerdFontMono-Regular.ttf" "$OUT"
echo "$OUT"
