# Licensing

All original source code, documentation, and packaging scripts authored by **Alex Proca** in this repository (`common/`, `itext-facade/`, `api/`, `mirror/`, `memio/`, `packaging/`, `docker/`, and Gradle build files) are **dual-licensed**:

1. **GNU Affero General Public License v3.0 (`AGPL-3.0-only`)** — see [LICENSE](LICENSE). Free and open source for anyone to use, study, modify, and redistribute (including over a network) under AGPL-3.0 terms.
2. **Commercial / Alternative License (`LicenseRef-EasyForMe-Commercial`)** — available directly from **Alex Proca** ([https://alexproca.eu](https://alexproca.eu)) for organizations that wish to embed, modify, redistribute, or operate the software as a hosted/SaaS service without AGPL-3.0 copyleft obligations.

Files authored by Alex Proca carry the header:

```java
// Copyright (c) 2016-2026 Alex Proca
// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
```

## Third-Party & ANAF Carve-Out (Not Covered by Commercial Licensing)

The following components come from ANAF (Agenția Națională de Administrare Fiscală) or third parties and are **not** included in or relicensed under a commercial license from Alex Proca:

| Component | Location / Source | License | Included in `-Pedition=commercial`? |
| --- | --- | --- | --- |
| ANAF DUKIntegrator GUI (`:gui`) | `DUKIntegrator/src/main/java/` | AGPL-3.0-or-later (ANAF) | **No** (excluded) |
| ANAF validator & PDF JARs | `DecValidation.jar`, `DecPdf.jar`, `Validator.jar`, `*Validator.jar`, `*Pdf.jar`, `lib/history/` | AGPL-3.0 (ANAF) | **No** (not bundled; fetched lazily at runtime by the user's instance) |
| iText 5.0.4 | `iText-5.0.4.jar` (via ANAF `update5`) | AGPL-3.0 (iText Group) | **No** (replaced by clean-room `:itext-facade` on PDFBox) |
| BouncyCastle 1.45 | `bcmail-jdk15-145.jar`, `bcprov-jdk15-145.jar` | MIT / BouncyCastle | **No** (replaced by `bcpkix-jdk18on` + `bcprov-jdk18on`) |
| ANAF DUKIntegrator help & configs | `api/src/main/resources/ajutor/`, `DUKIntegrator/config/` | ANAF | **No** (excluded) |

## Permissive Dependencies in the Commercial Edition (`-Pedition=commercial`)

When built with `-Pedition=commercial`, the `:api`, `:common`, `:itext-facade`, `:memio`, and `:mirror` modules depend only on permissive/CPE components:

| Dependency | License |
| --- | --- |
| `:itext-facade` & `:memio` (first-party modules) | Dual-licensed (`AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial`) |
| `org.duckdb:duckdb_jdbc` | MIT |
| `org.apache.pdfbox:pdfbox` (`pdfbox-io`, `fontbox`, `commons-logging`) | Apache-2.0 |
| `org.bouncycastle:bcpkix-jdk18on`, `org.bouncycastle:bcprov-jdk18on` | MIT |
| Eclipse Temurin / OpenJDK 25 | GPL-2.0 with Classpath Exception |

## Trademarks

The **easyforme** / **easyforme.ro** name, website, and logo are trademarks and brand assets of **Alex Proca** and are **not** granted under AGPL-3.0 or implied by cloning or redistributing this source repository. Forked distributions must use distinct branding.

## Building the Commercial Edition

The Gradle flag `-PuseItextFacade=true|false` controls whether the service uses clean-room `:itext-facade` + PDFBox (`true`) or ANAF's original `iText-5.0.4.jar` + `DUKIntegrator` (`false`):
- **Default AGPL build** (`-PuseItextFacade=false`): keeps ANAF's original `iText-5.0.4.jar` unchanged. You can opt in on an AGPL build with `./gradlew test :api:installDist -PuseItextFacade=true`.
- **Commercial edition** (`-Pedition=commercial`): defaults to `-PuseItextFacade=true` and rejects `-PuseItextFacade=false`.

```bash
# Run tests and assemble the commercial service distribution (zero AGPL modules or ANAF JARs)
./gradlew test :api:installDist -Pedition=commercial

# Create a portable commercial package (optionally supplying a customer license file)
./gradlew portable -Pedition=commercial -PcommercialLicenseFile=/path/to/LICENSE-COMMERCIAL.txt
```
