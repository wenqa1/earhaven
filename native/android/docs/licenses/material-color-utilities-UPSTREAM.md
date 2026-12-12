# material-color-utilities (embedded source)

EarHaven embeds the Apache-2.0 licensed `material-color-utilities` Java sources from
Material Components for Android, so dynamic color no longer has to call the
`@RestrictTo`-guarded `com.google.android.material.color.utilities` classes shipped inside
the Material Components AAR.

| | |
| --- | --- |
| Upstream repository | <https://github.com/material-components/material-components-android> |
| Upstream tag | `1.14.0` |
| Locked commit | `66c334b7946dabf33adfe1a2b7cad6bcaa4ea3ad` |
| Upstream path | `lib/java/com/google/android/material/color/utilities/` |
| Raw file URL | `https://raw.githubusercontent.com/material-components/material-components-android/66c334b7946dabf33adfe1a2b7cad6bcaa4ea3ad/lib/java/com/google/android/material/color/utilities/<File>.java` |
| Fetched | 2026-12-12 |
| Contents | 38 `.java` files, 250,929 bytes upstream |
| License | Apache-2.0, see [material-color-utilities-Apache-2.0.txt](material-color-utilities-Apache-2.0.txt) |
| Embedded at | `native/android/app/src/main/java/com/lastwave/app/materialcolor/` |

Do **not** re-fetch from upstream `main`: it has been refactored, and the refactored
algorithms produce different colors than the 1.14.0 sources EarHaven's golden baseline was
frozen against. Always fetch from the locked commit above.

## Modifications

Each embedded file:

- renames the package declaration from `com.google.android.material.color.utilities` to
  `com.lastwave.app.materialcolor`;
- removes the `androidx.annotation.RestrictTo` import, the static
  `RestrictTo.Scope.LIBRARY_GROUP` import and the `@RestrictTo(LIBRARY_GROUP)` annotation
  (the embedded copy is application code, so the library-group restriction does not apply);
- removes Error Prone annotations in `DynamicColor.java` (`@Var`) and `Scheme.java`
  (`@CheckReturnValue`, `@CanIgnoreReturnValue`), because
  `com.google.errorprone:error_prone_annotations` is not on the app compile classpath and
  no dependency was added for it (these annotations are compile-time only);
- adds one `// Modified 2026 by EarHaven: ...` note after the Apache-2.0 header.

No other code changes were made. The package rename and annotation removal do not change
runtime behavior; `Md3SchemeGoldenTest` freezes every dynamic-color ARGB value and enforces
that the embedded sources produce exactly the pre-migration colors.

## Upstream SHA-256

| File | SHA-256 |
| --- | --- |
| `Blend.java` | `f9c5ebb6cd507f976eac1e0cdae190b40d3f4aedc35a74416ced3129af170fe2` |
| `Cam16.java` | `3a99fd75796e0b72ad2aebd2a483c95a8661306c74f1523a9f921e91bc49e0eb` |
| `ColorUtils.java` | `2f88a72b30599f70f6160b0a65402ce29ac2ac5db87b2a3fe744dd0eb998b4e7` |
| `Contrast.java` | `b1214d3968a12d7418966771db0f802c3b232373340469e7686aaf7faabafa7d` |
| `ContrastCurve.java` | `e90d1c120add5b94c890af91ff6eb66fb13902858e200432f92b5b87cb62344b` |
| `CorePalette.java` | `5ba79a1e3e0fd464c0de93069416cc3f2ad72e3c78eb05519b36f8eef77a206c` |
| `DislikeAnalyzer.java` | `5191494ccd241907a965936edc872f79490e2b7d52071a7f1cf53baa821085e3` |
| `DynamicColor.java` | `b42c24948f383a1dd64edeefd1ccd62224a209edfa6c3215c9c68b3c152fe52c` |
| `DynamicScheme.java` | `d01e336bd06feec98bbe7fb15ea192e3d99823b5e6698a8d5654bcd497b8ccbc` |
| `Hct.java` | `370546c6a95f3ca420deea4b72baef8167530329b7ae523a9780783f1e36393d` |
| `HctSolver.java` | `5533a4a0fd908c113584492c6f3d798cf877c8fa9d7ec39e5386bdee4d86c354` |
| `MaterialDynamicColors.java` | `792b92964ad78e70532ca9fc97ec1c4b54585830e135e78a07d61354d7868e1d` |
| `MathUtils.java` | `e2e42acd52d0b79422e05e9b8a12587e11b4ec2db91e75f05b5647066e4d7cf3` |
| `PointProvider.java` | `747768746f60d0b5861d0d6d448b924fe3aa1d51eb3b93497cd193f93d20ea3d` |
| `PointProviderLab.java` | `7336079526a132bfb84247a4bfb7a6eb49805b48afe7afae3e020fee95f370ce` |
| `Quantizer.java` | `96bb8c206db9642d680978d1a5a50901f12ec73ebf214cdf16bd759243df9661` |
| `QuantizerCelebi.java` | `c73b90d753f4156a6b1e0f2cffcf2ab842e16528edc3a34b3de3006138d458ef` |
| `QuantizerMap.java` | `9a4ed44008eab36464be2c88632dc12a1ea5989598825ac1799359f87a1f92f2` |
| `QuantizerResult.java` | `a84678065321c3dd5ff69b386bd884884c54340274860b551058a5038a2e9799` |
| `QuantizerWsmeans.java` | `c4fc26da91340ab852ad2afd3bf263b69ef9f62074be92cd1334d290369d8176` |
| `QuantizerWu.java` | `554c07c412dc16cb302249aa5eb3549be96088e5919a1cbea446ef9d1039faf6` |
| `Scheme.java` | `6d16f1e6af2cd61a62c6aa2f3b35394843234616bbd8375e5771520194907fee` |
| `SchemeContent.java` | `a3d92547cd0018fef7827c6e4fdbd853cbb9c96da7867b3eccdd41f1ef901f90` |
| `SchemeExpressive.java` | `0bd406cb93e6886d7a8994bc67bef94ef01822e17342586929929ac696ab32f7` |
| `SchemeFidelity.java` | `0d075ffb773ddd91afcdfb4b0fa18c65bcd1412f841b378c162c6aca4902c66a` |
| `SchemeFruitSalad.java` | `8448bbc2aad55043ef4c09e72df6c045211cd86e3b2cdf31bae02d10f00c2433` |
| `SchemeMonochrome.java` | `f9fe6db5fce5ca7cb0d4f812484b1308fc9f4d844a839e4ae92cf6242e8ccba3` |
| `SchemeNeutral.java` | `76a777e6e63197ad2836c63bdc6e48c035eaa327ce72cd03b50e0eb2746413ab` |
| `SchemeRainbow.java` | `123315334b4d711b32a3fc5fef66d9bb8790c976040226fc1f0164ed10c871e1` |
| `SchemeTonalSpot.java` | `24357bf421c786c36977491f35397a633bd9d1edbe1cd727a3bf0dc00696755a` |
| `SchemeVibrant.java` | `b2278967ef42b9ad657ac9c1b941fd272520dc95d45169573f03009136b3a302` |
| `Score.java` | `b9e4c4ed97c973e5792bd006bc0ba9ada5b66f74dc28e4f35bbe676601bc8e57` |
| `TemperatureCache.java` | `0c0d79cc0e4486c2a0e27f6227288e32948262072da506aac2f8f88dcf6adfea` |
| `TonalPalette.java` | `008fd1beda3d7a63f55bce7ac8b6e907db17d853b3423b59864de2f6761407ee` |
| `ToneDeltaPair.java` | `6ad6a657926f05fc490579928b762dd04869e6cd980a99ece230c94f5cbb3ee1` |
| `TonePolarity.java` | `c5c0369f04777e0eb03d9f2bd86f90c6a8a2809271e09d867f34e96cddc74fc4` |
| `Variant.java` | `d0b2f5f13a843002f69d427e914953ac827aca5a39b6b313c0ad4ba09eacc5da` |
| `ViewingConditions.java` | `aca602f1f7ae5fb18e4069eaef6c2febfd46d6f4f96e63045cd500d2555ecac5` |

## Re-download and verify

Run this from any directory on a machine with `bash`, `curl` and GNU `sha256sum`:

```bash
#!/usr/bin/env bash
# Re-fetch the locked upstream sources and verify every SHA-256 against this document.
set -euo pipefail
commit=66c334b7946dabf33adfe1a2b7cad6bcaa4ea3ad
base="https://raw.githubusercontent.com/material-components/material-components-android/${commit}/lib/java/com/google/android/material/color/utilities"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

while read -r expected name; do
  curl -fsSL --retry 3 -o "$tmp/$name" "$base/$name"
  actual="$(sha256sum "$tmp/$name" | cut -d' ' -f1)"
  if [ "$actual" != "$expected" ]; then
    echo "SHA-256 mismatch: $name (expected $expected, got $actual)" >&2
    exit 1
  fi
done <<'SUMS'
f9c5ebb6cd507f976eac1e0cdae190b40d3f4aedc35a74416ced3129af170fe2  Blend.java
3a99fd75796e0b72ad2aebd2a483c95a8661306c74f1523a9f921e91bc49e0eb  Cam16.java
2f88a72b30599f70f6160b0a65402ce29ac2ac5db87b2a3fe744dd0eb998b4e7  ColorUtils.java
b1214d3968a12d7418966771db0f802c3b232373340469e7686aaf7faabafa7d  Contrast.java
e90d1c120add5b94c890af91ff6eb66fb13902858e200432f92b5b87cb62344b  ContrastCurve.java
5ba79a1e3e0fd464c0de93069416cc3f2ad72e3c78eb05519b36f8eef77a206c  CorePalette.java
5191494ccd241907a965936edc872f79490e2b7d52071a7f1cf53baa821085e3  DislikeAnalyzer.java
b42c24948f383a1dd64edeefd1ccd62224a209edfa6c3215c9c68b3c152fe52c  DynamicColor.java
d01e336bd06feec98bbe7fb15ea192e3d99823b5e6698a8d5654bcd497b8ccbc  DynamicScheme.java
370546c6a95f3ca420deea4b72baef8167530329b7ae523a9780783f1e36393d  Hct.java
5533a4a0fd908c113584492c6f3d798cf877c8fa9d7ec39e5386bdee4d86c354  HctSolver.java
792b92964ad78e70532ca9fc97ec1c4b54585830e135e78a07d61354d7868e1d  MaterialDynamicColors.java
e2e42acd52d0b79422e05e9b8a12587e11b4ec2db91e75f05b5647066e4d7cf3  MathUtils.java
747768746f60d0b5861d0d6d448b924fe3aa1d51eb3b93497cd193f93d20ea3d  PointProvider.java
7336079526a132bfb84247a4bfb7a6eb49805b48afe7afae3e020fee95f370ce  PointProviderLab.java
96bb8c206db9642d680978d1a5a50901f12ec73ebf214cdf16bd759243df9661  Quantizer.java
c73b90d753f4156a6b1e0f2cffcf2ab842e16528edc3a34b3de3006138d458ef  QuantizerCelebi.java
9a4ed44008eab36464be2c88632dc12a1ea5989598825ac1799359f87a1f92f2  QuantizerMap.java
a84678065321c3dd5ff69b386bd884884c54340274860b551058a5038a2e9799  QuantizerResult.java
c4fc26da91340ab852ad2afd3bf263b69ef9f62074be92cd1334d290369d8176  QuantizerWsmeans.java
554c07c412dc16cb302249aa5eb3549be96088e5919a1cbea446ef9d1039faf6  QuantizerWu.java
6d16f1e6af2cd61a62c6aa2f3b35394843234616bbd8375e5771520194907fee  Scheme.java
a3d92547cd0018fef7827c6e4fdbd853cbb9c96da7867b3eccdd41f1ef901f90  SchemeContent.java
0bd406cb93e6886d7a8994bc67bef94ef01822e17342586929929ac696ab32f7  SchemeExpressive.java
0d075ffb773ddd91afcdfb4b0fa18c65bcd1412f841b378c162c6aca4902c66a  SchemeFidelity.java
8448bbc2aad55043ef4c09e72df6c045211cd86e3b2cdf31bae02d10f00c2433  SchemeFruitSalad.java
f9fe6db5fce5ca7cb0d4f812484b1308fc9f4d844a839e4ae92cf6242e8ccba3  SchemeMonochrome.java
76a777e6e63197ad2836c63bdc6e48c035eaa327ce72cd03b50e0eb2746413ab  SchemeNeutral.java
123315334b4d711b32a3fc5fef66d9bb8790c976040226fc1f0164ed10c871e1  SchemeRainbow.java
24357bf421c786c36977491f35397a633bd9d1edbe1cd727a3bf0dc00696755a  SchemeTonalSpot.java
b2278967ef42b9ad657ac9c1b941fd272520dc95d45169573f03009136b3a302  SchemeVibrant.java
b9e4c4ed97c973e5792bd006bc0ba9ada5b66f74dc28e4f35bbe676601bc8e57  Score.java
0c0d79cc0e4486c2a0e27f6227288e32948262072da506aac2f8f88dcf6adfea  TemperatureCache.java
008fd1beda3d7a63f55bce7ac8b6e907db17d853b3423b59864de2f6761407ee  TonalPalette.java
6ad6a657926f05fc490579928b762dd04869e6cd980a99ece230c94f5cbb3ee1  ToneDeltaPair.java
c5c0369f04777e0eb03d9f2bd86f90c6a8a2809271e09d867f34e96cddc74fc4  TonePolarity.java
d0b2f5f13a843002f69d427e914953ac827aca5a39b6b313c0ad4ba09eacc5da  Variant.java
aca602f1f7ae5fb18e4069eaef6c2febfd46d6f4f96e63045cd500d2555ecac5  ViewingConditions.java
SUMS

echo "All 38 upstream files match their recorded SHA-256 values."
```

The canonical Apache-2.0 license text at
`material-color-utilities-Apache-2.0.txt` has SHA-256
`cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30`
(fetched from <https://www.apache.org/licenses/LICENSE-2.0.txt>).
