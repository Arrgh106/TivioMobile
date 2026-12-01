// Renders every Tivio brand image the mobile apps ship, from the glyphs of Tivio's logos
// (branding/tivio/*.svg). The accent dot takes the color of each app-icon / theme variant.
//
// Usage: node branding/tivio/make-icons.js <repo root> <preview dir>
// Needs @resvg/resvg-js (see branding/tivio/README.md).
const fs = require('fs');
const path = require('path');
const { Resvg } = require('@resvg/resvg-js');

const [repo, previewDir] = process.argv.slice(2);
const BG = '#090a0e';
const FG = '#f6f7f9';

// Accent dot per variant. "original" is Tivio's own purple.
const VARIANTS = {
  original: '#8B7CFF',
  arctic_blue: '#4DA6FF',
  emerald: '#22D37C',
  rose_gold: '#EC70A9',
  copper: '#D98A4E',
  graphite: '#AAB2BE',
  gold: '#E8A91C', // wordmark only (Gold theme)
};
const ICON_VARIANTS = ['original', 'arctic_blue', 'emerald', 'rose_gold', 'copper', 'graphite'];
const IOS_SET = {
  arctic_blue: 'AppIconArcticBlue', emerald: 'AppIconEmerald', rose_gold: 'AppIconRoseGold',
  copper: 'AppIconCopper', graphite: 'AppIconGraphite',
};

// "t" glyph exactly as in tivio-icon.svg (32x32 grid).
const glyph = (dot, fg = FG) => `
  <g transform="translate(5.4 2.7) scale(0.95)" fill="none" stroke="${fg}" stroke-width="4"
     stroke-linecap="round" stroke-linejoin="round">
    <path d="M6 4v15.5a4.5 4.5 0 0 0 4.5 4.5h1"/><path d="M2 10h9.5"/>
  </g>
  <circle cx="23.4" cy="8.4" r="3.2" fill="${dot}"/>`;

// "tivio" wordmark exactly as in tivio-logo-dark.svg (64x28 grid).
const wordmark = (dot, fg = FG) => `
  <g fill="none" stroke="${fg}" stroke-width="4" stroke-linecap="round" stroke-linejoin="round">
    <path d="M6 4v15.5a4.5 4.5 0 0 0 4.5 4.5h1"/><path d="M2 10h9.5"/><path d="M18 11v13"/>
    <path d="M24.5 11l6 13 6-13"/><path d="M43 11v13"/><circle cx="55.5" cy="17.5" r="6.5"/>
  </g>
  <circle cx="18" cy="4.25" r="2.25" fill="${fg}"/><circle cx="43" cy="4.25" r="2.25" fill="${dot}"/>`;

const svg = (w, h, viewBox, body) =>
  `<svg xmlns="http://www.w3.org/2000/svg" viewBox="${viewBox}" width="${w}" height="${h}">${body}</svg>`;
const png = (text, width) => new Resvg(text, { fitTo: { mode: 'width', value: width } }).render().asPng();

function write(file, data) {
  fs.mkdirSync(path.dirname(file), { recursive: true });
  fs.writeFileSync(file, data);
}
function removeIfExists(file) {
  if (fs.existsSync(file)) fs.unlinkSync(file);
}

const fullBleed = (dot) => svg(1024, 1024, '0 0 32 32', `<rect width="32" height="32" fill="${BG}"/>${glyph(dot)}`);
const roundedSquare = (dot) => svg(256, 256, '0 0 32 32',
  `<rect x="0.5" y="0.5" width="31" height="31" rx="6.5" fill="${BG}" stroke="#ffffff" stroke-opacity="0.16"/>${glyph(dot)}`);
// Android adaptive foreground: 108 canvas, 32-grid mapped onto 18..90 (inside the 66dp safe zone).
const adaptive = (body) => svg(108, 108, '0 0 108 108', `<g transform="translate(18 18) scale(2.25)">${body}</g>`);
const legacySquare = (dot) => svg(48, 48, '0 0 32 32', `<rect x="1" y="1" width="30" height="30" rx="6.5" fill="${BG}"/>${glyph(dot)}`);
const legacyRound = (dot) => svg(48, 48, '0 0 32 32',
  `<circle cx="16" cy="16" r="15" fill="${BG}"/><g transform="translate(16 16) scale(0.9) translate(-16 -16)">${glyph(dot)}</g>`);

// ---- iOS / iPadOS app icons (opaque, full bleed; the system applies the mask).
const assets = path.join(repo, 'iosApp/iosApp/Assets.xcassets');
const main = path.join(assets, 'AppIcon.appiconset');
write(path.join(main, 'app-icon-1024.png'), png(fullBleed(VARIANTS.original), 1024));
write(path.join(main, 'app-icon-1024-dark.png'), png(fullBleed(VARIANTS.original), 1024));
write(path.join(main, 'app-icon-1024-tinted.png'), png(svg(1024, 1024, '0 0 32 32', glyph('#c8c8c8', '#ffffff')), 1024));
for (const [variant, set] of Object.entries(IOS_SET)) {
  write(path.join(assets, `${set}.appiconset`, 'app-icon-1024.png'), png(fullBleed(VARIANTS[variant]), 1024));
}

// ---- Android launcher icons.
const res = path.join(repo, 'composeApp/src/androidMain/res');
const densities = { mdpi: 1, hdpi: 1.5, xhdpi: 2, xxhdpi: 3, xxxhdpi: 4 };
for (const [d, f] of Object.entries(densities)) {
  const dir = path.join(res, `mipmap-${d}`);
  const out = (name, text, size) => {
    removeIfExists(path.join(dir, `${name}.webp`));
    write(path.join(dir, `${name}.png`), png(text, Math.round(size * f)));
  };
  out('ic_launcher_monochrome', adaptive(glyph('#ffffff', '#ffffff')), 108);
  for (const variant of ICON_VARIANTS) {
    const suffix = variant === 'original' ? '' : `_${variant}`;
    const dot = VARIANTS[variant];
    out(`ic_launcher${suffix}_foreground`, adaptive(glyph(dot)), 108);
    out(`ic_launcher${suffix}`, legacySquare(dot), 48);
    if (variant === 'original') out('ic_launcher_round', legacyRound(dot), 48);
  }
}

// ---- Android 12+ system splash (windowSplashScreenAnimatedIcon): 1080 canvas, no
// background; the system masks to a circle of 2/3 the width, so the glyph sits inside it.
const splashDir = path.join(res, 'drawable-nodpi');
for (const variant of ICON_VARIANTS) {
  const suffix = variant === 'original' ? '' : `_${variant}`;
  removeIfExists(path.join(splashDir, `ic_splash_logo${suffix}.webp`));
  write(path.join(splashDir, `ic_splash_logo${suffix}.png`),
    png(svg(1080, 1080, '0 0 1080 1080', `<g transform="translate(188 188) scale(22)">${glyph(VARIANTS[variant])}</g>`), 1080));
}

// ---- In-app images (settings icon picker, sign-in / splash wordmark).
const drawable = path.join(repo, 'composeApp/src/commonMain/composeResources/drawable');
for (const variant of ICON_VARIANTS) {
  write(path.join(drawable, `app_icon_${variant}.png`), png(roundedSquare(VARIANTS[variant]), 256));
}
// Same canvas as the Nuvio wordmarks (1085x344) so layouts stay unchanged; logo centered.
const wordmarkCanvas = (dot) => svg(1085, 344, '0 0 1085 344',
  `<g transform="translate(${(1085 - 64 * 11) / 2} ${(344 - 28 * 11) / 2}) scale(11)">${wordmark(dot)}</g>`);
write(path.join(drawable, 'app_logo_wordmark.png'), png(wordmarkCanvas(VARIANTS.original), 1085));
for (const variant of Object.keys(VARIANTS)) {
  write(path.join(drawable, `app_logo_wordmark_${variant}.png`), png(wordmarkCanvas(VARIANTS[variant]), 1085));
}

// ---- Previews.
if (previewDir) {
  fs.mkdirSync(previewDir, { recursive: true });
  const row = ICON_VARIANTS.map((v, i) =>
    `<g transform="translate(${i * 36} 0)"><rect x="0.5" y="0.5" width="31" height="31" rx="6.5" fill="${BG}"/>${glyph(VARIANTS[v])}</g>`).join('');
  write(path.join(previewDir, 'icon-variants.png'), png(svg(1080, 160, `0 -2 ${ICON_VARIANTS.length * 36} 36`,
    `<rect x="-2" y="-2" width="400" height="40" fill="#2a2a2e"/>${row}`), 1080));
  write(path.join(previewDir, 'wordmark.png'), png(svg(1085, 344, '0 0 1085 344',
    `<rect width="1085" height="344" fill="${BG}"/>` + wordmarkCanvas(VARIANTS.original).replace(/^<svg[^>]*>|<\/svg>$/g, '')), 700));
}
console.log('done');
