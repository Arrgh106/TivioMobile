# Tivio brand assets

Copied from the Tivio backend repository (`Arrgh106/Tivio`, `.github/assets/`).

| File | Used for |
| --- | --- |
| `tivio-icon.svg` | App icon on Android, iPhone and iPad |
| `tivio-logo-dark.svg` | Wordmark on dark backgrounds (Apple TV app, splash) |
| `tivio-logo-light.svg` | Wordmark on light backgrounds |

Colors: background `#090A0E`, glyph `#F6F7F9`, accent dot `#8B7CFF`.

## Regenerate the app icons

```sh
npm install --prefix /tmp/svgtool @resvg/resvg-js@2.6.2
NODE_PATH=/tmp/svgtool/node_modules node branding/tivio/make-icons.js . /tmp/icon-preview
```

This writes the iOS `AppIcon.appiconset` images and the Android launcher
mipmaps (adaptive foreground and monochrome, plus legacy square and round).
