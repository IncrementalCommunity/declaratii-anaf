# Istoricul DUKIntegrator (interfața grafică ANAF)

Analiză din 2026-12-06 pe baza mirror-ului din `lib/` (toate căile de mai jos sunt relative la `lib/static/10/Anaf/`).

## Sursa din acest repository

Până la 2026-12-06, `DUKIntegrator/src/main/java` a fost sursa ANAF a versiunii **1.2.13.3.3** (septembrie 2013), adusă la primul commit (2016-03-17). De atunci este sursa 1.4.17.3.3 publicată de ANAF, plus modificarea din 1.4.18.3.3 portată din bytecode (vezi mai jos), adică versiunea pe care ANAF o distribuie azi.

Sursa 1.2.13.3.3 este și ea încă pe static.anaf.ro, deși nicio pagină nu o mai leagă: `Declaratii_R/AplicatiiDec/src_20140505.zip` (Last-Modified 2014-05-23), adusă în mirror după ce a fost găsită într-un fork al proiectului (jemish-virani); din ea vine sursa din primul commit.

ANAF leagă astăzi o singură arhivă de surse, legată ca „sursele” din [descarcare_declaratii.htm](https://static.anaf.ro/static/10/Anaf/Declaratii_R/descarcare_declaratii.htm): `Declaratii_R/AplicatiiDec/src_DUKIntegrator_20180911.zip`, versiunea **1.4.17.3.3** (Last-Modified 2018-09-11). Față de sursa din repository: Main, Integrator, Sign, VPdf și DUKFrame diferă (circa 1.500 de linii schimbate), Ajutor și Istoric sunt identice, iar SuperIntegrator există.

Versiunea curentă, **1.4.18.3.3** (2021-09-21, `update5/zz9`), nu are surse publicate. Comparat la nivel de bytecode cu 1.4.17 (`update5/zz8`), diferă doar în `pdf/VPdf` (interpretarea câmpului `universalCode` la validarea PDF-urilor) și în numărul versiunii; restul claselor sunt doar recompilate pentru Java 6 (class file 50, înainte 49).

## Versiunile publicate

| Versiune | Folder | Last-Modified | Ce s-a schimbat (din `DUKIntegratorIstoriaVersiunilor.txt` și din jar) |
| --- | --- | --- | --- |
| 1.4.18.3.3 | update5/zz9 | 2021-09-21 | VPdf: universalCode; build Java 1.7.0_80, țintă Java 6. Fără surse, fără intrare în istoric |
| 1.4.17.3.3 | update5/zz8 | 2018-09-07 | Sursele publicate (src_DUKIntegrator_20180911.zip); config.properties nou (cc2); Download 11 (dd5). Fără intrare în istoric |
| 1.3.16.3.3 | update5/zz7 | 2016-11-10 | Publicată în aceeași zi cu 1.3.15; diferă doar Main și DUKFrame |
| 1.3.15.3.3 | update5/zz6 | 2016-11-10 | Token epass3000, corecție semnare Athena, prefixe la fișierul de erori, Download 10 |
| 1.2.14.3.3 | update5/zz5 | 2015-03-26 | SuperIntegrator pentru dezvoltatori, versiune multilimbă (D399) |
| 1.2.13.3.3 | update5/zz4 | 2013-09-23 | Semnare MSCAPI pe Java 64 biți; **sursa din acest repository** |
| 1.2.12.3.3 | update5/zz3 | 2013-02-21 | Validare dată și CNP |
| 1.2.11.2.3 | update5/zz2 | 2013-01-24 | Meniu (dezinstalare, opțiuni, ajutor, istoric), proxy cu parolă, ajutor.chm |
| 1.2.10.2.3 | update5/zz1 | 2012-03-13 | Validare PDF (VPdf), pachetul pdf_sign devine pdf |
| 1.2.9.1.3 | update5/zz | 2012-01-31 | Limită PDF 10 MB |
| 1.2.8.1.3 | update4/zz | 2012-01-09 | Params mutat în DecValidation.jar, semnare MSCAPI ca rezervă |
| 1.2.7.1.2 | update3/zz | 2011-12-06 | Prima versiune păstrată pe server |

Versiunile 1.1.1–1.2.6 (octombrie–decembrie 2011) apar doar în istoric; jar-urile lor nu mai sunt pe static.anaf.ro. Manifestul `update1` (integrator 1.3.15.3.3) a rămas înghețat în 2016; `update5` (1.4.18.3.3) este cel folosit azi de DUKIntegrator.

Componentele publicate odată cu interfața: Download.jar (dd … dd5, versiunile 6–11 ale descărcătorului), librăriile proprii DecValidation/DecPdf/Validator (ss … ss8, ultima 2021-09-21), iText 5.0.4 și BouncyCastle 1.45 (ii, neschimbate din 2011), fișierele de configurare pentru tokenuri (cc … cc2, ultimul token adăugat: cryptoID în 2020).
