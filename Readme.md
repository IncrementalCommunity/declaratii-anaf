# Descriere

Acest proiect este o variantă **NEOFICIALA** a softului J de depus declarații de pe [site-ul ANAF](https://www.anaf.ro/anaf/internet/ANAF/servicii_online/declaratii_electronice/descarcare_declaratii). 
Librariile sunt descarcate de pe site-ul ANAF. Proiectul utilizează **gradle** ca mecanism de build. 
Proiectul este menținut de [Incremental Community](http://incrementalcommunity.ro).

# Arhitectura

![Arhitectura](schema.png)


# De ce e nevoie de acest soft ?

Pentru creearea programatica a declaratiilor dupa ce xml-ul a fost generat. DUKIntegrator este disponibil doar in mod GUI si doar pentru windows.

# Sursele

* DUKIntegrator - [Site-ul ANAF](https://www.anaf.ro/anaf/internet/ANAF/servicii_online/declaratii_electronice/descarcare_declaratii)
* Lista librăriilor de validare/creeare pdf pentru fiecare declaratie sunt disponibile [aici](https://static.anaf.ro/static/10/Anaf/update5/versiuni.xml), iar paginile declarațiilor [aici](https://static.anaf.ro/static/10/Anaf/Declaratii_R/descarcare_declaratii.htm); toate sunt oglindite în `lib/`
* Wrapper pentru validatoare creat de comunitate

# Build

Proiectul folosește Gradle (Kotlin DSL) și are trei module:
- `mirror` - oglinda static.anaf.ro din `lib/` (task-urile `updateFromANAF`, `verifyAnafMirror`, `importAnafHistory`; rulează și singur: `java -jar mirror.jar sync|verify|import-history`)
- `api` - serviciul HTTP și interfața web pentru validare, PDF, semnare și verificare PDF; rulează pe serverul HTTP din JDK (`com.sun.net.httpserver`, un fir virtual pe cerere), fără alte biblioteci în afara celor ANAF
- `gui` (în directorul DUKIntegrator) - interfața grafică DUKIntegrator pentru validare și semnare

## Opțiuni de build

Din directorul rădăcină, puteți rula:
```bash
# Build toate modulele
./gradlew build

# Build doar modulul API
./gradlew :api:build

# Build doar modulul GUI
./gradlew :gui:build

# Instalare pentru rulare
./gradlew installDist
```

## Rulare API din linia de comandă

Pentru a rula API-ul fără Docker:
```bash
# Creează distribuția
./gradlew :api:installDist

# Rulează aplicația
cd api/build/install/api/bin
./api    # pe Unix/Mac
api.bat  # pe Windows
```

## Rulare GUI din linia de comandă

Pentru a rula interfața grafică:
```bash
# Creează distribuția
./gradlew :gui:installDist

# Rulează aplicația
cd DUKIntegrator/build/install/gui/bin
./gui    # pe Unix/Mac
gui.bat  # pe Windows
```

## Oglinda static.anaf.ro în `lib/`

Directorul `lib/` este o oglindă a tot ce publică ANAF pe static.anaf.ro pentru DUKIntegrator, cu toate versiunile publicate, de la început:

* `lib/static/10/Anaf/...` – câte un fișier pentru fiecare URL, exact cum îl servește ANAF (`lib/<cale>` = `https://static.anaf.ro/<cale>`):
  * manifestele DUKIntegrator `update1`, `update3`, `update4`, `update5` (`versiuni.xml`) și fișierele listate în ele;
  * toate folderele numerotate ale fiecărei declarații (`update5/D300`, `D300_1` … `D300_27`): ANAF păstrează acolo fiecare versiune de validator (`*Validator.jar`), generator PDF (`*Pdf.jar`) și istoric (`*IstoriaVersiunilor.txt`);
  * paginile declarațiilor din `Declaratii_R` și tot ce leagă ele: PDF-urile inteligente (soft A), arhivele soft J, structurile și regulile de validare (PDF, DOC, XLSX), schemele XSD.
* `lib/history/...` – copiile pe care ANAF le-a suprascris la același URL (`<nume>@<data>_<sha8>.<ext>`), inclusiv jar-urile din istoricul acestui repository care nu mai există pe ANAF.
* `lib/catalog.xml` – fiecare fișier: URL, sha256, mărime, Last-Modified, când a apărut, sursele (manifest, pagină, folder numerotat) și copiile păstrate în `lib/history`.

Nimic nu se șterge: un fișier retras de ANAF rămâne, marcat `gone` în catalog.

```bash
# Sincronizare: fișiere noi, fișierele manifestului curent și paginile (prima rulare descarcă ~3,3 GB)
./gradlew updateFromANAF

# Re-verifică și fișierele istorice deja descărcate
./gradlew updateFromANAF -PanafRecheck

# Verifică sha256 pentru tot ce e în lib/ față de catalog
./gradlew verifyAnafMirror

git add lib api/config/versiuniCurente.txt api/src/main/resources/packages.txt
git commit -m "Oglinda ANAF actualizată"
```

`updateFromANAF` rescrie și `api/config/versiuniCurente.txt` și `api/src/main/resources/packages.txt` din manifestul curent `update5`. Modulele `api` și `gui` compilează cu jar-urile manifestului curent, citite din oglindă.

# Docker

Imaginile publice sunt pe GitHub Container Registry, sub IncrementalCommunity:

* `ghcr.io/incrementalcommunity/declaratii-anaf` – serviciul, cu oglinda ANAF inclusă: `docker run -p 8080:8080 --tmpfs /tmp/anaf ghcr.io/incrementalcommunity/declaratii-anaf`
* `ghcr.io/incrementalcommunity/declaratii-anaf-mirror` – doar oglinda (`/anaf`, ca `lib/`), pentru cine o vrea fără serviciu.

Fiecare are eticheta `latest` și una cu data (de ex. `2026-12-07`). Workflow-ul `.github/workflows/anaf-mirror.yml` le reconstruiește săptămânal: sincronizează cu static.anaf.ro, verifică față de `lib/catalog.xml`, rulează testele și publică; imaginea oglinzii primește doar un strat nou cu fișierele schimbate (`docker/build-mirror-image.sh`).

Local:

```bash
./gradlew :api:installDist
docker/build-mirror-image.sh declaratii-anaf-mirror:local
docker build -f docker/service.Dockerfile --build-arg MIRROR=declaratii-anaf-mirror:local -t declaratii-anaf .
DECLARATII_ANAF_IMAGE=declaratii-anaf docker compose -f api/docker-compose.yaml up -d
```

## Runtime Java micșorat (jlink)

Serviciul și jar-urile ANAF folosesc doar câteva module JDK, listate în `docker/runtime-modules.txt`: `java.base`, `java.desktop` (iText), `java.naming`, `java.sql` (interfața validatoarelor), `java.net.http`, `jdk.httpserver`, plus cele cerute prin reflecție sau la rulare: `jdk.crypto.cryptoki` (semnarea cu cardul), `jdk.charsets`, `jdk.localedata` (doar `ro` și `en`). Lista vine din `jdeps --print-module-deps` peste jar-urile serviciului și peste toate cele 4.071 de jar-uri de validare și PDF din oglindă (acestea cer doar `java.base` și `java.sql`).

```bash
./gradlew :api:installDist :api:jlinkRuntime          # api/build/jre, ~54 MB în loc de ~294 MB cât are JDK-ul
JAVA_HOME=api/build/jre PORT=8080 api/build/install/api/bin/api
```

Imaginea Docker a serviciului folosește același runtime, pe `debian:bookworm-slim`.

## Requirements

 * Java 25 (build cu Gradle 9 prin `./gradlew`; toolchain-ul Java 25 este căutat pe calculator, nu descărcat)
 * git

# Licența

Deoarece iText-5.0.4 este folosit la DUKIntegrator și la librăriile de validare, licența codului trebuie să fie AGPL. O copie a licenței în engleză se află în fișierul LICENSE.

# Dezvoltare GUI

Pentru modificări ale interfeței grafice din modulul `gui` (DUKIntegrator), este recomandat să folosiți Apache NetBeans IDE. Acesta oferă un editor vizual pentru interfețe Swing și gestionează automat codul generat.

## Configurare NetBeans

1. Descărcați și instalați [Apache NetBeans](https://netbeans.apache.org/front/main/download/)
2. Deschideți proiectul în NetBeans folosind "Open Project" și selectând directorul rădăcină
3. Expandați modulul `gui` din Projects
4. Fișierele de interfață (.java) pot fi deschise în modul Design pentru editare vizuală

# Cum pot să ajut ?

[Registrul problemelor este aici](https://github.com/IncrementalDevelopment/declaratii-anaf/issues)

* Poți să faci o propunere de îmbunătățire 
* Poți să rezolvi o problemă și să faci un pull request

# Exemplu validare/generare utilizand API

```
# build
./gradlew :api:installDist

# Start server (din directorul api, ca să găsească ../lib/catalog.xml; altfel ANAF_MIRROR=/cale/la/lib)
cd api && PORT=8080 build/install/api/bin/api

# Declarația și versiunea recunoscute din XML (namespace-ul sau elementul rădăcină; versiunea: cea curentă,
# apoi de la cea mai nouă la cea mai veche, prima care nu respinge perioada sau tipul: cod -4 sau -8)
curl -F "file=@examples/D390.xml" http://localhost:8080/forms/validate
curl -F "file=@examples/D390.xml" http://localhost:8080/forms/pdf -o d390.pdf
# Forțat: form= alege validatorul, version= versiunea (latest = cea din manifestul curent)
curl -F "file=@examples/D390.xml" "http://localhost:8080/forms/validate?form=D390&version=D390_5"

# Orice versiune a unei declarații
curl http://localhost:8080/forms                         # declarații, versiunea curentă, câte versiuni sunt păstrate
curl http://localhost:8080/forms/D390/versions           # toate versiunile, de la cea mai veche
curl -F "file=@examples/D390.xml" http://localhost:8080/forms/D390/validate                  # fără version: autodetectată
curl -F "file=@examples/D390.xml" "http://localhost:8080/forms/D390/validate?version=D390_5"   # sau version=5
curl -F "file=@examples/D390.xml" "http://localhost:8080/forms/D390/pdf?version=latest" -o d390.pdf
curl -H "Content-Type: application/xml" --data-binary @examples/D390.xml http://localhost:8080/forms/D390/validate

# Orice fișier din oglindă, la calea lui de pe static.anaf.ro
curl -O http://localhost:8080/anaf/static/10/Anaf/Declaratii_R/AplicatiiDec/d300_v12_11022026.xml
curl http://localhost:8080/health

# /upload: versiunea curentă, declarația dată de decName
curl -F "file=@examples/D106.xml" -F "decName=d106" http://localhost:8080/upload -o d106.pdf
# fără erori: PDF-ul (X-Result-Code, X-Validation-Message URL-encoded); cu erori: 422 și {"resultCode","message","decName"}
curl -F "file=@examples/D106.xml" -F "decName=d106" "http://localhost:8080/upload?validateOnly=true"
# numai validare, fără PDF: {"resultCode":0,"message":"Validare fara erori \n","decName":"d106"}
```

Fișierul trimis poate fi și o arhivă ZIP: cu un singur XML pentru validare, PDF și semnare, cu un singur PDF pentru verificarea și semnarea unui PDF (arhiva e recunoscută după conținut, oricum s-ar numi; folderele și intrările `__MACOSX` sunt ignorate).

Serviciul nu păstrează nimic și, implicit, nu scrie nimic pe disc: XML-ul, raportul de erori și PDF-ul fiecărei cereri există doar în memoria procesului (antetul `X-Files: memory`, câmpul `files` în JSON).

Validatoarele și generatoarele ANAF lucrează cu căi de fișiere. Modulul `memio` le dă fișiere în memorie: căile de sub `/anaf-mem/` nu ajung niciodată pe disc, celelalte merg pe disc ca înainte.
- Jar-urile comune ANAF (`DecValidation`, `DecPdf`, `Validator`) sunt folosite ca copii modificate, scrise la build în `build/anaf-patched/` (task-ul `patchAnafShared`, cu sha256 în `patched.txt`); oglinda din `lib/` rămâne identică cu ce publică ANAF.
- Jar-urile fiecărei versiuni de declarație sunt modificate la încărcare, în class loader-ul versiunii: `FileOutputStream`, `FileInputStream`, `FileReader`, `FileWriter`, `File.exists/delete/length/...`, `SAXParser.parse`, `DocumentBuilder.parse` și `PdfFileSpecification.fileEmbedded` din iText trec prin `memio` (JDK ClassFile API). Toate cele 2.033 de versiuni din oglindă sunt acoperite.
- O versiune care ar folosi alt acces la fișiere rulează automat pe disc, într-un folder privat sub `ANAF_WORKDIR` (implicit folderul temporar al sistemului; poate fi `tmpfs` sau un RAM disk), șters înainte de răspuns. `ANAF_IN_MEMORY=false` oprește modul în memorie.
- Semnarea lucrează tot în memorie. Verificarea unui PDF (`/pdf/check`, codul DUKIntegrator) folosește încă un folder privat, șters la final.

Fiecare versiune se încarcă într-un class loader propriu (toate versiunile unei declarații folosesc aceleași pachete Java, de ex. `d300validator`); interfețele comune `dec.Validation` și `pdf.PdfCreation`, iText și BouncyCastle vin din aplicație. Răspunsul spune declarația și versiunea folosite (`form`, `version`, `validatorVersion`), cum a fost recunoscută declarația (`detected`) și versiunile încercate (`autodetect`). Cel mult `ANAF_AUTODETECT_MAX` versiuni (implicit 60) sunt încercate.

# Interfața web și semnarea

Pagina de pe `/` face ce face DUKIntegrator: validare, PDF (cu ZIP atașat pentru declarațiile care îl cer), opțiunile validatorului, semnare cu certificat calificat și verificarea unui PDF (structură, atașament, semnătură, XML-ul din el, PDF vs. XML). Pentru fiecare declarație arată și ce publică ANAF: PDF-urile inteligente (soft A), arhivele soft J, anexele de validare și schemele XSD, toate din oglindă.

```
curl http://localhost:8080/forms/D112/options                       # opțiunile validatorului și dacă se atașează ZIP
curl http://localhost:8080/forms/D300/documents                     # soft A, soft J, anexe, XSD publicate de ANAF
curl http://localhost:8080/sign/tokens                              # fișierele .cfg ale cardurilor și dacă driverul există
curl -F file=@D300.xml -F token=gemalto -F pin=**** http://localhost:8080/forms/sign -o d300-semnat.pdf
curl -F file=@d300.pdf -F token=gemalto -F pin=**** http://localhost:8080/pdf/sign -o d300-semnat.pdf
curl -F file=@d300-semnat.pdf http://localhost:8080/pdf/check
```

Semnarea rulează pe calculatorul la care este conectat cardul, adică acolo unde rulează serviciul. Cardurile sunt descrise de fișierele `.cfg` din `DUKIntegrator/config` (sau din `ANAF_SIGN_CONFIG`): `library` este driverul PKCS#11 al cardului (pe Mac o bibliotecă `.dylib` a producătorului; fișierele ANAF au căi Windows și trebuie corectate), `algorithm` poate fi `sunpkcs11` (implicit), `mscapi` (Windows) sau `p12` (atunci `library` este un fișier `.p12` lângă `.cfg`). Dacă pe card sunt mai multe certificate, răspunsul este 409 cu lista lor; se alege cu `certificate` (alias, serie sau o parte din subiect).

## Acces de pe alt calculator

| Variabilă | Implicit | Efect |
| --- | --- | --- |
| `HOST` | `127.0.0.1` | `0.0.0.0` ca serviciul să fie accesibil din rețea (de exemplu un card conectat la acest calculator, folosit de pe altul) |
| `ANAF_TOKEN` | – | apelurile de pe alt calculator trebuie să trimită `Authorization: Bearer <token>`; fără el, semnarea de pe alt calculator este refuzată |
| `ANAF_TOKEN_SCOPE` | `remote` | `all` cere tokenul și de pe acest calculator (de exemplu în spatele unui reverse proxy local) |
| `ANAF_TLS_KEYSTORE`, `ANAF_TLS_PASSWORD` | – | HTTPS cu un keystore PKCS#12 sau JKS; fără HTTPS tokenul și PIN-ul trec necriptate prin rețea (serviciul avertizează la pornire; alternativ, tunel SSH sau VPN) |
| `ANAF_SIGN_CONFIG` | `DUKIntegrator/config` | folderul cu fișierele `.cfg` ale cardurilor |

```
HOST=0.0.0.0 ANAF_TOKEN=$(openssl rand -hex 24) ANAF_TLS_KEYSTORE=/cale/server.p12 ANAF_TLS_PASSWORD=... build/install/api/bin/api
```

În pagină, tokenul se introduce la „Acces de pe alt calculator” și rămâne doar în fila browserului.

# Exemplu validare/generare din java

```
    private Result validateXmlDecl(String declName) throws IOException {

        File xmlFile = new File("examples", declName + ".xml");

        return Result.generateFromXMLString(fileToString(xmlFile), declName);
    }
```

# Lista declaratiilor care pot fi validate/generate

```
A4200
A4201
A4202
A4203
B900
C168
C310
C801
C802
D017
D085
D092
D100
D101G
D101
D104
D106
D107
D108
D10
D110
D112
D114
D119
D120
D130
D163
D169
D169n
D177
D179
D180
D200
D201
D204
D205
D207
D208
D212
D216
D220
D221
D223
D230
D300
D301
D307
D311
D318
D390
D392
D393
D394
D395
D398
D399
D401
D402
D403
D406
D5
D600
D603
D6
D700
D710
D7
D8
D9
DAC6
F3000
F4101
F4102
F4103
F4105
F4109
F7000
L153
N012
N014
P1000
P2000
P4000
P5000
R404
R405
S1001
S1002
S1003
S1004
S1005
S1006
S1007
S1008
S1009
S1010
S1011
S1012
S1013
S1014
S1015
S1016
S1017
S1018
S1019
S1020
S1021
S1022
S1023
S1024
S1025
S1026
S1027
S1028
S1029
S1030
S1031
S1032
S1033
S1034
S1035
S1036
S1037
S1038
S1039
S1040
S1041
S1042
S1043
S1044
S1045
S1046
S1047
S1048
S1049
S1050
S1051
S1052
S1053
S1054
S1055
S1056
S1057
S1058
S1059
S1060
S1061
S1070
S1072
S1073
S1074
S1075
S1076
S1077
S1078
S1100
S1110
S1120
S1121
S1122
S1123
S1124
S1125
S1126
S1127
S1128
T100
T101
```