#!/usr/bin/env bash
# Re-render the documentation images from the app's own code (Paparazzi, no phone needed)
# and copy them to docs/images/. Every value in them comes from the simulated heater.
set -euo pipefail
cd "$(dirname "$0")/../android"
./gradlew --console=plain -q recordPaparazziDebug
src=app/src/test/snapshots/images
for name in heating settings dark widget; do
  cp "$src/caravan.heat_ScreenshotTest_${name}.png" "../docs/images/${name}.png"
done
# The three app screens side by side, for the README and the app specification.
cd ../docs/images
magick heating.png settings.png dark.png -bordercolor '#8B9496' -border 1 -bordercolor '#F1F3F2' -border 12 +append screens.png
magick widget.png -bordercolor '#3A2A24' -border 1 -fuzz 3% -trim +repage -border 16 widget.png
# The web page in site/ shows the same screens.
for name in heating settings dark; do cp "$name.png" ../../site/img/; done
ls -1
