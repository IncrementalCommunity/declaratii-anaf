# easyforme.app

Aplicația care include DUKIntegrator și face mai mult: validare, PDF și semnare pentru declarațiile fiscale ANAF, printr-un serviciu HTTP și o pagină web, cu **toate versiunile** validatoarelor publicate de ANAF pentru DUKIntegrator, din 2011 până azi ([easyforme.ro](https://easyforme.ro)).

> Proiect **neoficial**, întreținut de [Alex Proca](https://github.com/alexproca). Validatoarele, generatoarele PDF și documentația aparțin ANAF și sunt preluate neschimbate de pe [static.anaf.ro](https://static.anaf.ro/static/10/Anaf/Declaratii_R/descarcare_declaratii.htm).

## Descarcă easyforme.app

Aplicația desktop **easyforme.app** (fereastra DUKIntegrator, serviciul, tray-ul, folderul monitorizat și asistentul AI), cu Java 25 inclus, descărcare directă:

| Sistem | Descărcare directă |
| --- | --- |
| Windows (x64) | [`easyforme.app-windows-x64.msi`](https://github.com/IncrementalCommunity/easyforme-app/releases/latest/download/easyforme.app-windows-x64.msi) |
| macOS, Apple Silicon (M1–M4) | [`easyforme.app-macos-arm64.dmg`](https://github.com/IncrementalCommunity/easyforme-app/releases/latest/download/easyforme.app-macos-arm64.dmg) |
| macOS, Intel | [`easyforme.app-macos-x64.dmg`](https://github.com/IncrementalCommunity/easyforme-app/releases/latest/download/easyforme.app-macos-x64.dmg) |
| Linux (x64) | [`easyforme.app-linux-amd64.deb`](https://github.com/IncrementalCommunity/easyforme-app/releases/latest/download/easyforme.app-linux-amd64.deb) |
| Linux (ARM64) | [`easyforme.app-linux-arm64.deb`](https://github.com/IncrementalCommunity/easyforme-app/releases/latest/download/easyforme.app-linux-arm64.deb) |

Aplicațiile nu sunt semnate: la prima pornire macOS și Windows cer o confirmare ([detalii](#descărcare)). Pentru servere fără interfață grafică folosiți imaginea [Docker](#docker) sau sursele. Toate pachetele: [Releases](https://github.com/IncrementalCommunity/easyforme-app/releases).

## Folder monitorizat (aplicația din tray)

Din tray › „Folder monitorizat” se alege un folder și se pornește monitorizarea. Aplicația se uită la câteva secunde prin folder și prin toate subfolderele lui și prelucrează fiecare declarație nouă, ca modul batch:

| Puneți în folder | Apare lângă ea |
| --- | --- |
| `test1_168.xml` și, dacă trebuie atașat ceva, `test1_168.zip` | `test1_168.pdf` (cu ZIP-ul atașat) și `test1_168.ok.txt` cu raportul validatorului |
| cu semnarea automată pornită | `test1_168-semnat.pdf` și `test1_168.ok.txt` |
| o declarație cu erori, sau semnarea nu merge | `test1_168.err.txt` cu motivul |

- **Ce e făcut nu se reface:** `nume.ok.txt` sau `nume.err.txt` arată că declarația a fost prelucrată. Ștergeți-l și declarația e prelucrată din nou (de exemplu după ce ați corectat XML-ul sau ați conectat cardul).
- **Fișierele copiate** sunt luate abia după ce nu se mai schimbă câteva secunde, ca o copiere în curs să nu fie citită pe jumătate.
- **Semnarea automată:** din același meniu se alege cardul (fișierul `.cfg`) și se dă PIN-ul. PIN-ul rămâne doar în memorie, până la ieșirea din aplicație, sau vine din `ANAF_PIN`/`ANAF_PIN_FILE`. Dacă semnarea eșuează (PIN greșit, card lipsă), declarația primește `.err.txt`, semnarea automată se oprește ca PIN-ul să nu blocheze cardul, iar următoarele declarații primesc PDF nesemnat până când semnarea e pornită din nou.
- Folderul, starea și cardul se țin minte în `monitorizare.properties`, în folderul `easyforme.app` al utilizatorului.

## Asistent AI pentru C168 și D212 (MCP)

Aplicația **easyforme.app** descărcată (`.dmg`, `.msi`, `.deb`) rulează și serviciul în fundal (fereastra DUKIntegrator și serviciul folosesc același cache pentru validatoarele aduse, deci nimic nu se descarcă de două ori), cu o iconiță în tray (bara de meniu pe macOS): fereastra se poate închide, iar din tray se redeschide, se deschide pagina web sau folderul cu PDF-uri. Prin același serviciu se poate conecta un asistent AI, prin [MCP](https://modelcontextprotocol.io) (Model Context Protocol), care completează declarația punând întrebări:

1. Persoana spune ce vrea („am închiriat apartamentul, ce trebuie să depun?”).
2. Asistentul întreabă pe rând ce lipsește (nume, CNP, adrese, contract, chirie) și confirmă datele.
3. `easyforme.app` construiește XML-ul, îl validează cu validatorul ANAF și scrie PDF-ul în folderul de documente al aplicației.
4. Persoana încarcă PDF-ul în SPV. Fără semnătură electronică.

Conectarea, din tray › „Conectare asistent AI (MCP)…”, care arată și copiază configurația:

- **Claude Desktop** (sau alt client MCP pe stdio): în `claude_desktop_config.json` (Settings › Developer › Edit Config)

  ```json
  { "mcpServers": { "easyforme.app": { "command": "/Applications/easyforme.app/Contents/MacOS/easyforme", "args": ["mcp"] } } }
  ```

  Pe Windows `command` este calea către `easyforme.app.exe`; din build-ul de serviciu, `api mcp`.
- **Clienți MCP pe HTTP**: `http://127.0.0.1:5180/mcp` cât timp aplicația rulează (la fel și serviciul `declaratii-anaf` pornit separat).

Unelte:

| Unealtă | Ce face |
| --- | --- |
| `create_c168` | Înregistrarea contractului de închiriere: proprietar, contract, chiriași și contractul scanat (atașat ca ZIP); și actul adițional (`amendment`), încetarea (`termination`) sau cererea rectificativă (`correction`). |
| `create_d212_rent` | Declarația unică pentru chirii: calculează venitul net (20% cheltuieli forfetare) și impozitul (10%); refuză, cu explicație, cazurile cu CASS. |
| `validate_xml`, `create_pdf` | Orice formular: validare și PDF dintr-un XML scris de asistent. |
| `watched_folder_info`, `submit_to_watched_folder`, `watched_folder_result` | Calea prin [folderul monitorizat](#folder-monitorizat-aplicația-din-tray): asistentul scrie XML-ul (și ZIP-ul) acolo și citește rezultatul (`nume.ok.txt` sau `nume.err.txt`); aplicația din tray face PDF-ul și îl semnează dacă are cardul și PIN-ul. Serviciul rămâne pentru documentație și validare. |
| `list_forms`, `form_info`, `get_schema`, `get_structure`, `read_document` | Orice formular din mirror: versiunea curentă, documentele ANAF (instrucțiuni, structura, schema XSD, PDF-ul inteligent, istoricul versiunilor) citite ca text, regulile fiecărui câmp. Așa asistentul poate completa și alte formulare decât cele două de mai sus. |
| `efactura_create` | Construiește o factură electronică (UBL, CIUS-RO) din furnizor, cumpărător și linii, calculează valorile și TVA-ul pe cote și salvează XML-ul. Nu o trimite. |
| `etransport_info`, `etransport_check` | Schema RO e-Transport v2 și exemplele ANAF, apoi verificarea XML-ului unei notificări față de schemă și salvarea lui. Nu îl trimite. |
| `anaf_test_upload`, `anaf_test_status` | Încarcă factura sau notificarea în mediul de **test** al ANAF cu certificatul de pe card și citește starea. În producție nu se încarcă nimic de aici. |
| `archive_search` | Caută în arhiva locală a mesajelor SPV și a facturilor electronice primite. |
| `smart_pdf_fields`, `fill_smart_pdf` | Formularele pe care ANAF le publică doar ca PDF inteligent, fără validator Java (de exemplu Z017, chestionarul pentru rezidența fiscală la plecarea din România, sau Z015): câmpurile se citesc din scriptul PDF-ului (`fnXML`), iar asistentul completează PDF-ul ANAF cu datele persoanei. Persoana îl deschide în Adobe Reader, apasă Validare (care atașează XML-ul și cere arhiva ZIP), apoi îl depune în SPV. |

Totul rulează pe calculatorul persoanei: datele nu pleacă nicăieri în afară de asistentul ales; serviciul ascultă doar pe `127.0.0.1` și refuză paginile web de pe alte site-uri. Asistentul nu dă sfaturi fiscale; sumele le verifică persoana.

## Pentru persoane fizice: C168 și D212

Două formulare pe care le depune o persoană fizică obișnuită, nu o firmă, și pe care DUKIntegrator le validează și le transformă în PDF:

- **C168, cererea de înregistrare a contractului de închiriere.** Proprietarul care închiriază o locuință (sau alt bun) înregistrează contractul la ANAF în 30 de zile de la semnare, la fel orice modificare și încetarea lui (OPANAF 161/2025). La cerere se atașează contractul: în PDF-ul C168 intră, pe lângă XML, o arhivă ZIP cu contractul scanat.
- **D212, declarația unică.** O depune cine are venituri pe care nu i le declară angajatorul: chirii, activități independente sau PFA, drepturi de autor, investiții, venituri din străinătate, sau cine vrea să-și plătească singur asigurarea de sănătate (CASS). Pentru veniturile unui an se depune până la 25 mai a anului următor.

**Nu e nevoie de semnătură electronică.** O persoană fizică depune PDF-ul nesemnat în Spațiul Privat Virtual (SPV) propriu, în care intră cu utilizator și parolă: autentificarea în SPV ține loc de semnătură. Certificatul calificat (cardul) rămâne necesar doar pentru depunerea pe e-guvernare.ro, de exemplu de către firme sau contabili.

Cele două merg împreună pentru o chirie: C168 când se semnează contractul, D212 în anul următor pentru chiria încasată. Exemplele din `api/examples` arată exact acest caz, pentru o persoană inventată:

| Exemplu | Ce arată |
| --- | --- |
| [`C168.xml`](api/examples/C168.xml) + [`C168.zip`](api/examples/C168.zip) | Ion Popescu închiriază un apartament din București cu 2.000 lei pe lună, din 1 ianuarie 2025, și înregistrează contractul. ZIP-ul cu contractul ajunge în PDF. |
| [`D212.xml`](api/examples/D212.xml) | Declarația unică pentru chiria din 2025: venit brut 24.000 lei, cheltuieli forfetare 20% (4.800), venit net 19.200, impozit 10% = 1.920 lei. Sub pragul de 6 salarii minime, deci fără CASS. |

```bash
curl -F file=@api/examples/C168.xml -F zip=@api/examples/C168.zip http://127.0.0.1:5180/forms/pdf -o c168.pdf
curl -F file=@api/examples/D212.xml http://127.0.0.1:5180/forms/pdf -o d212.pdf
```

PDF-urile rezultate se încarcă așa cum sunt în SPV, la depunerea de declarații.

**D212 complet:** pagina **`/formular/d212`** are toate secțiunile declarației unice (versiunea curentă, v11), ca în PDF-ul inteligent ANAF: venituri din România pe toate categoriile (activități independente, drepturi de autor, chirii, agricole, investiții, alte surse), pe bază de norme, din străinătate, CAS, CASS, rezumatul de plată sau de restituit, bonificațiile, opțiunea pentru CASS în anul în curs și persoanele aflate în întreținere. Modelul (171 de câmpuri în 13 secțiuni, cu etichetele și valorile permise) e luat din validatorul ANAF și din documentul ANAF de structură (`api/src/main/resources/d212-v11.json`). Se calculează singure: venitul net, cheltuielile forfetare de 20% la chirii, impozitul de 10%, creditul fiscal pentru străinătate, CASS pe praguri (6, 12, 24 de salarii minime), opțiunea CASS și totalurile de plată; celelalte câmpuri rămân de completat, iar „Verifică” trimite declarația la validatorul ANAF și marchează câmpurile cu erori. Datele se pot salva și reîncărca (JSON). `POST /formular/d212/complet` primește aceleași date (`?pdf=true` pentru PDF).

Fără curl și fără asistent AI: pagina **`/formular`** a serviciului (în aplicație, din tray › „Formulare C168 și D212”) are formulare pentru cele două cazuri. Se completează datele, se atașează contractul la C168, iar pagina dă PDF-ul validat. Sunt formularele proiectului, nu o copie a formularului web ANAF; produc același XML și același PDF, cu același cod ca uneltele MCP (`POST /formular/c168` și `/formular/d212`, cu datele în câmpul `data` și contractul în câmpurile `contract`).

Sumele sunt doar un exemplu, nu un sfat fiscal; regulile și pragurile se schimbă de la an la an. Testele `NaturalPersonsTest` verifică exemplele cu validatoarele ANAF curente.

![Cum circulă o declarație: de la ce publică ANAF, prin mirror și packaging, până la serviciu și înapoi la cine a trimis-o](docs/flow.svg)

## Ce face

- **Validează** un XML de declarație (sau un folder întreg, în modul batch) și întoarce raportul validatorului ANAF, sau **creează PDF-ul inteligent** gata de depus.
- **Recunoaște singur** declarația (din namespace-ul sau elementul rădăcină al XML-ului) și versiunea potrivită, sau folosește versiunea cerută, de exemplu `D300_5`.
- **Semnează** PDF-ul cu un certificat calificat (card sau token PKCS#11) și **verifică** un PDF semnat: structură, atașament, semnătură, XML-ul din el.
- **Nu scrie nimic pe disc**: XML-ul, raportul de erori și PDF-ul există doar în memoria procesului, pe durata cererii.
- Ține un **mirror complet** al ce publică ANAF pentru DUKIntegrator: manifeste, 2.034 de versiuni de validatoare, PDF-uri inteligente, anexe de validare și scheme XSD.

## Pornire rapidă

Cu Docker (imaginea conține și mirror-ul ANAF):

```bash
docker run -p 8080:8080 --tmpfs /tmp/anaf ghcr.io/incrementalcommunity/easyforme-server
```

Sau varianta lazy, mult mai mică, care aduce de pe static.anaf.ro doar versiunile de care are nevoie (vezi [Lazy mirror](#lazy-mirror)):

```bash
docker run -p 8080:8080 --tmpfs /tmp/anaf -v anaf-cache:/anaf/static ghcr.io/incrementalcommunity/easyforme-server:lazy
```

Fără Docker și fără Java instalat: descărcați pachetul pentru sistemul dumneavoastră din [Releases](https://github.com/IncrementalCommunity/easyforme-app/releases) (vezi [Descărcare](#descărcare)).

Din surse (Java 25):

```bash
./gradlew :api:installDist
cd api && build/install/api/bin/api
```

Deschideți http://127.0.0.1:5180 sau trimiteți o declarație:

```bash
curl -F "file=@api/examples/D390.xml" http://127.0.0.1:5180/forms/pdf -o d390.pdf
```

Pornit singur, la autentificare (macOS), pentru programele care validează declarații prin HTTP: [`packaging/macos/ro.incremental.declaratii-anaf.plist`](packaging/macos/ro.incremental.declaratii-anaf.plist) rulează aplicația instalată (`/Applications/easyforme.app`) în modul `serve`, fără fereastră, pe portul 8080 (aplicația din tray rămâne pe 5180), și o repornește dacă se oprește. Instalare și oprire: comentariul din fișier.

## Descărcare

Fiecare [release](https://github.com/IncrementalCommunity/easyforme-app/releases) publică **5 pachete desktop `easyforme.app`** pentru Windows (`x64`), macOS (Apple Silicon și Intel) și Linux (`amd64` și `arm64`), fiecare cu propriul Java 25 redus, deci fără nimic altceva de instalat. Niciunul nu conține validatoarele ANAF: le aduce de pe static.anaf.ro prima dată când e nevoie de ele, cu verificare sha256, și le păstrează.

| Pachet | Sistem | Instalare și pornire |
| --- | --- | --- |
| [`easyforme.app-windows-x64.msi`](https://github.com/IncrementalCommunity/easyforme-app/releases/latest/download/easyforme.app-windows-x64.msi) | Windows (x64) | Dublu clic pe `.msi` și porniți `easyforme.app` din meniul Start |
| [`easyforme.app-macos-arm64.dmg`](https://github.com/IncrementalCommunity/easyforme-app/releases/latest/download/easyforme.app-macos-arm64.dmg) | macOS (Apple Silicon) | Deschideți `.dmg` și trageți `easyforme.app` în Applications |
| [`easyforme.app-macos-x64.dmg`](https://github.com/IncrementalCommunity/easyforme-app/releases/latest/download/easyforme.app-macos-x64.dmg) | macOS (Intel) | Deschideți `.dmg` și trageți `easyforme.app` în Applications |
| [`easyforme.app-linux-amd64.deb`](https://github.com/IncrementalCommunity/easyforme-app/releases/latest/download/easyforme.app-linux-amd64.deb) | Linux (x64) | Instalați `.deb` (`sudo apt install ./easyforme.app-linux-amd64.deb`) și porniți din meniul de aplicații |
| [`easyforme.app-linux-arm64.deb`](https://github.com/IncrementalCommunity/easyforme-app/releases/latest/download/easyforme.app-linux-arm64.deb) | Linux (ARM64) | Instalați `.deb` (`sudo apt install ./easyforme.app-linux-arm64.deb`) și porniți din meniul de aplicații |

- **Configurarea și cache-ul** stau în folderul utilizatorului: `~/Library/Application Support/easyforme.app` (macOS), `%LOCALAPPDATA%\easyforme.app` (Windows), `~/.local/share/easyforme.app` (Linux), iar cache-ul validatoarelor în `~/Library/Caches/easyforme.app`, `%LOCALAPPDATA%\easyforme.app-cache` sau `~/.cache/easyforme.app` (`ANAF_CACHE` / `ANAF_MIRROR` le pot schimba; folderele anterioare `easyforme.ro` / `DUKIntegrator` / `declaratii-anaf` se migrează automat la prima pornire).
- **Aplicațiile nu sunt semnate.** macOS blochează la prima pornire o aplicație descărcată care nu e semnată de un dezvoltator Apple: încercați o dată să o deschideți, apoi System Settings › Privacy & Security › Open Anyway (sau `xattr -dr com.apple.quarantine "/Applications/easyforme.app"`). Windows poate afișa SmartScreen: More info › Run anyway.
- **Semnarea cu cardul** are nevoie de driverul PKCS#11 al cardului; în `config/*.cfg` din pachet, `library` trebuie să indice driverul de pe sistemul dumneavoastră (pe Windows poate fi folosit și `algorithm=mscapi`, certificatul din Windows).

Pachetele desktop se construiesc local cu `./gradlew appPackage -PanafBundleForms=false` (în `build/app`), iar pachetele portable pentru serviciu/CLI cu `./gradlew portable -PanafBundleForms=false` (în `build/portable`). Workflow-ul [`.github/workflows/release.yml`](.github/workflows/release.yml) construiește și publică cele 5 instalatoare `easyforme.app` la push-ul unui tag `v<versiune>`.

## API

| Metodă și cale | Ce face |
| --- | --- |
| `POST /forms/validate` | Validează. Declarația și versiunea se recunosc din XML; `?form=D390` și `?version=D390_5` (sau `5`, sau `latest`) le forțează; `?options=` alege opțiunea validatorului. Răspuns JSON. |
| `POST /forms/pdf` | Validează și întoarce PDF-ul; cu erori, 422 și raportul în JSON. Câmpul `zip` atașează o arhivă la PDF, pentru declarațiile care o cer. |
| `POST /forms/sign` | Validează, creează PDF-ul și îl semnează: câmpurile `token` (cardul), `pin`, opțional `certificate`. |
| `POST /forms/{form}/validate`, `/forms/{form}/pdf` | La fel, cu declarația în cale. |
| `POST /upload` | Versiunea curentă, declarația dată de `decName`: întoarce PDF-ul sau, cu erori, 422 și motivul; `?validateOnly=true` nu creează PDF. |
| `POST /pdf/check`, `POST /pdf/sign` | Verifică, respectiv semnează, un PDF. |
| `GET /forms`, `/forms/{form}/versions`, `/forms/{form}/options`, `/forms/{form}/documents` | Declarațiile, versiunile fiecăreia, opțiunile validatorului, ce publică ANAF pentru declarație (soft A, soft J, anexe, XSD). |
| `GET /anaf/{cale}` | Orice fișier din mirror, la calea lui de pe static.anaf.ro (header `X-Sha256`). |
| Câmpul `zip` (la `/forms/pdf` și `/forms/sign`) | Arhiva cu documentele de atașat la PDF, de exemplu contractul la C168; păstrează în PDF numele cu care a fost trimisă. Pentru formularele la care ANAF o cere (`GET /forms/{form}/options` spune `"zip": "required"`), PDF-ul nu se face fără ea. |
| `GET /mirror/{cale}` | static.anaf.ro prin acest server: paginile, manifestele și celelalte fișiere text au legăturile spre static.anaf.ro rescrise spre `/mirror/` al serverului ([Când static.anaf.ro nu merge](#când-staticanafro-nu-merge)). |
| `GET /sign/tokens`, `/health`, `/available`, `/ajutor` | Cardurile configurate, starea mirror-ului, verificare de funcționare, ajutorul DUKIntegrator. |

Fișierul se trimite ca `multipart/form-data` (câmpul `file`) sau, la `/forms/…`, direct în corpul cererii; poate fi și o arhivă ZIP care conține un singur XML (sau PDF, pentru `/pdf/…`). Codurile de rezultat sunt cele ale validatoarelor ANAF: `0` fără erori, peste 0 doar atenționări, sub 0 erori.

## Batch: un folder întreg, de exemplu din cron

Același program, pornit cu `batch` în loc de modul server (`bin/api batch`, și în imaginea Docker), validează toate declarațiile dintr-un folder, fără server și fără HTTP, și lasă lângă fiecare:

| Fișier | Când |
| --- | --- |
| `nume.pdf` (`nume-semnat.pdf` cu `--sign`) | declarația nu are erori |
| `nume.wrn.txt` | validatorul a dat atenționări (PDF-ul se creează oricum) |
| `nume.err.txt` | declarația a fost respinsă: codul și raportul validatorului |
| `nume.ok.txt` | cu `--validate-only`, fără erori (nu se creează PDF) |

```bash
bin/api batch /date/declaratii --recursive                        # PDF sau .err.txt pentru fiecare XML (sau ZIP cu un XML)
bin/api batch /date/declaratii --out /date/rezultate --validate-only
ANAF_PIN_FILE=/etc/anaf/pin bin/api batch /date/declaratii --sign gemalto   # PDF semnat cu cardul
```

Documentele de atașat la PDF (contractul la C168) stau lângă declarație, ca la DUKIntegrator-ul oficial: `nume.zip` lângă `nume.xml` intră în PDF-ul lui `nume.xml` și nu e tratat ca declarație.

O declarație al cărei rezultat e mai nou decât ea (și decât ZIP-ul ei) este sărită, deci rularea repetată nu reface nimic (`--force` reface tot). Codul de ieșire: `0` toate au trecut, `1` cel puțin una respinsă, `2` eroare de folosire sau de semnare. La prima semnare eșuată rularea batch se oprește, ca un PIN greșit să nu blocheze cardul încercat pe fiecare fișier. PIN-ul vine din `ANAF_PIN` sau din fișierul din `ANAF_PIN_FILE`, niciodată din linia de comandă. Alte opțiuni: `--form D300` și `--version D300_27` forțează declarația și versiunea, `--certificate` alege certificatul de pe card.

Exemplu de cron, în fiecare oră:

```
0 * * * *  cd /opt/declaratii-anaf && ANAF_PIN_FILE=/etc/anaf/pin bin/api batch /date/declaratii --sign gemalto >> /var/log/anaf-batch.log 2>&1
```

Cu Docker (fără semnare, cardul fiind pe calculatorul gazdă):

```bash
docker run --rm -v /date/declaratii:/date ghcr.io/incrementalcommunity/easyforme-server batch /date --recursive
```

Cu un serviciu deja pornit, același lucru se poate face și prin HTTP, de exemplu `for f in *.xml; do curl -sf -F file=@"$f" 127.0.0.1:5180/forms/pdf -o "${f%.xml}.pdf" || curl -s -F file=@"$f" 127.0.0.1:5180/forms/validate > "${f%.xml}.err.txt"; done`.

## Cum facem packaging pentru ce publică ANAF

ANAF publică pentru DUKIntegrator două lucruri, iar sincronizarea (`./gradlew updateFromANAF`) le aduce pe amândouă în `lib/`, la aceeași cale ca pe server (`lib/<cale>` = `https://static.anaf.ro/<cale>`):

| Ce publică ANAF | Unde ajunge | Observații |
| --- | --- | --- |
| Manifestele DUKIntegrator `update1`…`update5/versiuni.xml` și fișierele listate (iText, BouncyCastle, DecValidation, DecPdf, configurări de carduri, documentație) | `lib/static/10/Anaf/update5/…` | `update5` este manifestul folosit azi de DUKIntegrator. |
| Toate folderele numerotate ale fiecărei declarații: `update5/D300`, `D300_1` … `D300_27` | `lib/static/10/Anaf/update5/D300_27/…` | Singurul loc unde ANAF păstrează versiunile vechi: validator, generator PDF și istoric pentru fiecare. |
| Paginile declarațiilor din `Declaratii_R` (cu subfolderele, de ex. situațiile financiare) și tot ce leagă: PDF-uri inteligente (soft A), arhive soft J, anexe de validări, scheme XSD, instrucțiuni și ghiduri (PDF, DOC, RTF, CHM), XLSX | `lib/static/10/Anaf/Declaratii_R/…` | 655 de pagini; legăturile moarte de pe ANAF sunt notate ca `missing`. |
| Pagina ANAF a DUKIntegrator și kitul pentru Windows cu Java inclus | `lib/static/DUKIntegrator/…` | |
| Fișiere pe care ANAF le-a suprascris la același URL | `lib/history/…/nume@dată_sha8.ext` | Inclusiv jar-urile din istoricul acestui repository care nu mai există pe ANAF. |

`lib/catalog.xml` descrie fiecare fișier: URL, sha256, mărime, Last-Modified, când a apărut și când s-a schimbat, ce manifest sau pagină îl listează. `./gradlew verifyAnafMirror` recalculează sha256 pentru tot. Nimic nu se șterge din mirror; o sincronizare fără noutăți durează câteva secunde.

La build, mirror-ul rămâne neatins, iar packaging-ul arată așa:

- **Jar-urile comune ANAF** (`DecValidation`, `DecPdf`, `Validator`) sunt folosite ca copii modificate, scrise în `build/anaf-patched/` (task-ul `patchAnafShared`, cu sha256 în `patched.txt`), în care accesul la fișiere trece prin modulul `memio`.
- **Jar-urile fiecărei versiuni de declarație** sunt modificate la încărcare, în class loader-ul propriu versiunii, cu JDK ClassFile API. Așa, versiuni diferite ale aceleiași declarații (toate folosesc aceleași pachete Java, de ex. `d300validator`) rulează alături.
- **Imaginea mirror** (`ghcr.io/incrementalcommunity/declaratii-anaf-mirror`) conține `lib/` la `/anaf`; fiecare actualizare adaugă un singur layer, cu fișierele schimbate (`docker/build-mirror-image.sh`).
- **Imaginea serviciului** (`ghcr.io/incrementalcommunity/easyforme-server`) adaugă serviciul și un runtime Java 25 de 54 MB, construit cu `jlink` numai din modulele JDK folosite (`docker/runtime-modules.txt`).
- **Imaginea lazy** (tag-ul `lazy`, `docker/lazy.Dockerfile`) are același serviciu și runtime, dar din mirror doar `catalog.xml`.

## Lazy mirror

Serviciul nu are nevoie de tot mirror-ul. Dacă în folderul mirror-ului este doar `catalog.xml`, serviciul listează totuși toate versiunile, iar când sosește un XML care are nevoie de o versiune lipsă, aduce jar-urile ei (validator și PDF), verifică sha256 cu cel din catalog și le păstrează în folderul mirror-ului pentru data următoare. La fel pentru fișierele de sub `/anaf/…` și `/mirror/…` (PDF-uri inteligente, anexe, XSD, pagini).

Sursele, în ordinea din `ANAF_SOURCES` (implicit `ghcr,anaf`):

- **`ghcr`**: copia de pe GitHub, [`ghcr.io/incrementalcommunity/declaratii-anaf-files`](https://github.com/orgs/IncrementalCommunity/packages). Workflow-ul săptămânal urcă acolo, cu `oras`, fiecare fișier nou din mirror ca blob separat (`docker/push-files.py`). Adresa unui blob este sha256-ul lui, pe care catalogul îl are pentru fiecare fișier, deci serviciul îl cere direct (`/v2/…/blobs/sha256:<sha>`), cu clientul HTTP din JDK, fără bibliotecă ORAS. Merge și când static.anaf.ro nu merge, și are și fișierele pe care ANAF le-a șters sau suprascris (`lib/history`).
- **`anaf`**: static.anaf.ro, la adresa fișierului. Prima declarație de un anumit tip durează cu o jumătate de secundă mai mult; următoarele, nimic în plus.

- Dacă ANAF servește alt conținut decât cel din catalog, fișierul este refuzat și cererea primește eroarea; catalogul se actualizează cu `./gradlew updateFromANAF` (sau cu o imagine mai nouă).
- Fișierele pe care ANAF le-a suprascris (cele din `lib/history`) vin doar din copia de pe GitHub.
- Recunoașterea automată încearcă versiunile pe rând; fiecare versiune încercată se aduce, deci la un XML greu de recunoscut pot fi aduse câteva versiuni.
- `ANAF_OFFLINE=true` oprește descărcările: se folosesc doar fișierele deja aduse. `/health` arată câte fișiere sunt local (`filesLocal`) din câte are catalogul (`files`).

Din surse, lazy mirror-ul e un folder cu `catalog.xml`:

```bash
mkdir -p ~/anaf && cp lib/catalog.xml ~/anaf/
ANAF_MIRROR=~/anaf api/build/install/api/bin/api
```

Workflow-ul `.github/workflows/anaf-mirror.yml` face toate acestea săptămânal: sincronizează, verifică, rulează testele, publică imaginile (tag-ul cu data și `latest`), urcă fișierele noi în `declaratii-anaf-files` și, dacă ANAF a publicat ceva nou, deschide un pull request cu catalogul și lista fișierelor noi sau schimbate (unul singur: cel din săptămâna trecută, dacă nu a fost unit, este închis în favoarea celui nou). Pentru asta, în setările repository-ului trebuie bifat „Allow GitHub Actions to create and approve pull requests”.

## Când static.anaf.ro nu merge

Ruta `/mirror/` a serviciului (complet sau lazy) arată ca static.anaf.ro: aceleași căi, aceleași fișiere, iar în pagini, în manifestele `versiuni.xml` și în celelalte fișiere text legăturile spre static.anaf.ro sunt rescrise spre server. Se servește doar ce are catalogul (nu e un proxy deschis); un serviciu lazy aduce fișierul de pe GitHub sau de pe ANAF la prima cerere și apoi îl servește din cache.

- În browser: http://127.0.0.1:5180/mirror duce la pagina de descărcare a declarațiilor.
- DUKIntegrator-ul oficial ANAF își ia actualizările din `config/config.properties`: cu `xurlVersiuni=http://<server>:5180/mirror/static/10/Anaf/update5/versiuni.xml`, manifestul și toate jar-urile pe care le listează vin de la server.
- În spatele unui proxy, adresa folosită în legături vine din `X-Forwarded-Proto` și `X-Forwarded-Host`.

## Fișiere doar în memorie

Validatoarele și generatoarele ANAF lucrează cu căi de fișiere. Modulul `memio` le dă fișiere în memorie: o cale de sub `/anaf-mem/` nu ajunge niciodată pe disc, orice altă cale merge pe disc ca înainte. Apelurile ANAF la `FileOutputStream`, `FileInputStream`, `FileReader`, `FileWriter`, `File.exists/delete/length/…`, `SAXParser.parse`, `DocumentBuilder.parse` și `PdfFileSpecification.fileEmbedded` sunt redirecționate acolo. Toate cele 2.033 de versiuni din mirror sunt acoperite; o versiune care ar folosi alt acces la fișiere rulează automat într-un folder privat sub `ANAF_WORKDIR`, șters înainte de răspuns. Header-ul `X-Files` (sau câmpul `files` din JSON) spune cum a rulat cererea. Construit cu `-PanafMemio=false` (de exemplu `./gradlew installDist -PanafMemio=false`), programul folosește jar-urile ANAF exact cum le publică ANAF și lucrează doar în foldere private pe disc; jar-ul `memio` rămâne în program, nefolosit, pentru că codul de semnare îi numește clasele.

Cererile rulează pe rând (validatoarele ANAF țin stare în câmpuri statice), în ordinea sosirii.

## Semnare și acces de pe alt calculator

Semnarea rulează pe calculatorul la care este conectat cardul, adică acolo unde rulează serviciul. Driverul cardului se găsește singur: fișierele `.cfg` venite de la ANAF au căi Windows (`C:\WINDOWS\system32\eTPKCS11.dll`…), iar dacă driverul din `.cfg` nu există pe calculator, DUKIntegrator caută în locurile obișnuite driverele PKCS#11 (SafeNet/Thales eToken și IDPrime, Gemalto Classic Client, Bit4id, Athena, Oberthur/IDEMIA, OpenSC; pe macOS `/usr/local/lib`, `/Library/Frameworks/eToken.framework`, pe Linux `/usr/lib…`, pe Windows `System32` și `Program Files`) și îl folosește pe primul care vede cardul. Cardurile sunt descrise de fișierele `.cfg` din `DUKIntegrator/config` (sau din `ANAF_SIGN_CONFIG`): `library` este driverul PKCS#11 al cardului (se poate scrie explicit, dacă detectarea nu alege driverul potrivit), `algorithm` poate fi `sunpkcs11` (implicit), `mscapi` (Windows) sau `p12` (un fișier `.p12` lângă `.cfg`). Dacă pe card sunt mai multe certificate, răspunsul este 409 cu lista lor, iar alegerea se face cu `certificate` (alias, serie sau o parte din subiect).

Implicit serviciul ascultă doar pe `127.0.0.1`. Pentru un card conectat la un calculator și folosit de pe altul:

```bash
HOST=0.0.0.0 ANAF_TOKEN=$(openssl rand -hex 24) ANAF_TLS_KEYSTORE=server.p12 ANAF_TLS_PASSWORD=… build/install/api/bin/api
```

Apelurile de pe alt calculator trimit atunci `Authorization: Bearer <token>`; fără `ANAF_TOKEN`, semnarea de pe alt calculator este refuzată. O pagină web de pe alt site nu poate folosi serviciul prin browserul unui vizitator, decât dacă e în `ANAF_ALLOWED_ORIGINS`.

### SPV cu certificatul de pe card

Pentru un program de pe același calculator (de exemplu un program de contabilitate), serviciul citește mesajele din Spațiul Privat Virtual cu certificatul de pe card, ca certificat de client TLS către serviciile web ANAF. Apelurile `/spv/v1` de mai jos nu păstrează nimic: listează și transmit; arhiva locală e descrisă mai jos.

| Apel | Ce face |
| --- | --- |
| `GET /version`, `GET /status` | versiunile API (`spv: 1`) și dacă e deschisă o sesiune; fără cheie |
| `GET /spv/v1/session` | starea sesiunii: `open`, certificatul (subiect, amprentă) sau motivul închiderii |
| `POST /spv/v1/session/request` | `{"reason": "...", "certificate": "..."}`: cere o sesiune; în aplicație persoana acceptă în fereastra ei (202; 409 dacă o cerere așteaptă deja) |
| `GET /spv/v1/messages?days=1..60` | lista ANAF, fără CNP și seria certificatului; 423 fără sesiune |
| `GET /spv/v1/messages/{id}` | mesajul (PDF sau ZIP) cu `X-Content-Sha256`; 423 fără sesiune |

În aplicație, tray › „Mesaje SPV” deschide pagina `/spv`: sesiunea se deschide de acolo, cu un clic, iar mesajele apar ca în SPV (ultimele 5–60 de zile, pe pagini de câte 20, cu filtre după tip și CIF și căutare), cu vizualizare și descărcare. Când un program cere o sesiune, aplicația deschide aceeași pagină, cu cererea lui deasupra; sesiunea durează cât e pagina deschisă.

**Arhiva locală.** ANAF ține mesajele doar o perioadă, așa că pagina `/spv` arată arhiva de pe calculator: fișierele stau în `arhiva/` din folderul easyforme.ro al utilizatorului (sau `ANAF_ARCHIVE`), iar o bază de date ține evidența lor. „Sincronizează” deschide sesiunea cu cardul, aduce mesajele SPV din ultimele 60 de zile și facturile electronice ale fiecărui CIF pentru care certificatul are drepturi, doar pe cele care nu sunt deja în arhivă (după sursă și id-ul ANAF), apoi închide sesiunea. Același lucru se întâmplă singur la pornire și la fiecare 4 ore (`ANAF_SPV_SYNC_HOURS`, `0` oprește), numai cu fișierul PIN; dacă cardul refuză PIN-ul, sincronizarea automată se oprește până reușește una pornită de persoană. La mesaje noi apare o notificare de sistem și se trimite un `POST` JSON (`event`, `count`, `messages` cu sursă, id, tip, CIF, dată, detalii; fără documente) către fiecare adresă din `webhooks.txt` (același folder, un URL pe linie); o adresă care nu răspunde e sărită. Baza de date este DuckDB (`arhiva.duckdb`), în spatele unei interfețe (`Archive.Store`); `ANAF_DB_URL` (cu `ANAF_DB_USER`, `ANAF_DB_PASSWORD`) alege altă bază JDBC al cărei driver e pe classpath.

Facturile electronice vin de la ANAF ca ZIP (XML-ul facturii și semnătura ministerului); XML-ul și datele principale (număr, dată, furnizor, cumpărător, total) se țin și în baza de date, iar la descărcare se face și un PDF al facturii, pus lângă ZIP cu același nume, în `<CIF>/efactura/achizitii` (facturi primite), `vanzari` (trimise) sau `altele` (erori, mesaje), pe an și lună. Arhiva are CIF-ul pe primul nivel (`<CIF>/spv`, `<CIF>/efactura`, `<CIF>/recipisa`), deci documentele unei firme sunt un singur folder, de copiat ca atare (făcut local din XML, cu un font al calculatorului pentru diacritice; `ANAF_PDF_FONT` și `ANAF_PDF_FONT_BOLD` aleg altul). Pagina arată acest PDF, la fel ca pe celelalte documente, iar în folderul arhivei factura se poate citi direct. Pentru alte programe, cu aceeași cheie ca SPV: `GET /archive/v1/messages?source=spv|efactura&tip=&cif=&q=&page=&size=`, `GET /archive/v1/messages/{sursă}/{id}` (documentul), `GET /archive/v1/invoices/{id}` (datele și XML-ul facturii) și `/archive/v1/invoices/{id}/pdf`, `GET`/`POST /archive/v1/sync` (starea, respectiv pornirea unei sincronizări, numai cu fișierul PIN).

**Recipise.** „Sincronizează recipise” primește textul e-mailului „Documente noi SPV” de la ANAF, ia din liniile „recipisa pentru CIF …, numar_inregistrare INTERNT-<index>-…” CIF-ul și indexul, întreabă o dată pentru fiecare CIF pagina publică ANAF de stare a declarațiilor (`epatrim.anaf.ro/StareD112`, ultimele trei luni) și pune în arhivă recipisele PDF care lipsesc, cu tipul declarației, numărul de înregistrare și starea. Fără card. Fereastra are două file: „Depuse prin internet” (textul e-mailului) și „Depuse la ghișeu” (câte o pereche CIF și număr de înregistrare pe linie, despărțite prin spațiu, virgulă, punct și virgulă sau tab); textul e citit în browser pe măsură ce e scris, iar perechile găsite se văd sub el înainte de trimitere. Documentele fără recipisă pe pagina ANAF (mai vechi de 60 de zile, sau cu altă stare) sunt notate în arhivă fără PDF și se actualizează la o sincronizare ulterioară. Pentru alte programe: `POST /archive/v1/receipts` cu textul ca atare, `{"text": "..."}` sau `{"pairs": [{"cif": "...", "id": "...", "ghiseu": true}]}`.

**Export.** „Exportă arhiva” face un ZIP pentru una, mai multe sau toate firmele: folderele lor și o bază `arhiva.duckdb` doar cu datele lor, bun de predat unui client sau de păstrat ca backup; despachetat ca folder de arhivă al altui easyforme.ro, este arhiva acelor firme. Pentru alte programe: `GET /archive/v1/export?cif=a,b` (sau `cif=all`).

Fiecare apel `/spv` cere `Authorization: Bearer <cheie>`: cheia se creează la prima pornire în `spv-key`, în folderul easyforme.ro al utilizatorului (citibil doar de el), sau vine din `ANAF_SPV_KEY` / `ANAF_SPV_KEY_FILE`. PIN-ul nu trece prin API: vine din fișierul PIN al folderului monitorizat sau îl scrie persoana în fereastră. În aplicație, SPV răspunde doar apelurilor de pe calculator (nu dintr-o pagină web), iar sesiunea se închide când scoateți cardul, închideți fereastra sesiunii, blocați ecranul, calculatorul doarme sau se schimbă utilizatorul. Într-un container, PIN-ul vine dintr-un Docker secret (`ANAF_PIN_FILE=/run/secrets/...`), sesiunea se deschide la cerere cât timp cardul e accesibil, iar apelurile pot veni și din rețeaua containerelor.

### Registrele publice ANAF

Pentru programele de pe calculator, fără card: `POST /registers/v1/vat` (registrul TVA, v9), `/registers/v1/efactura` (registrul RO e-Factura), `/registers/v1/farmers` (agricultori, regim special), `/registers/v1/religious` (unități de cult), cu `{"codes": [123, ...], "date": "aaaa-ll-zz"}`, și `GET /registers/v1/statements?year=aaaa&cui=123` (bilanțul anual). Răspunsul este JSON-ul ANAF, cu data întrebată și momentul interogării (`fetchedAt`). Se respectă limitele ANAF: 100, respectiv 500 de coduri pe cerere (listele mai lungi se împart) și o cerere pe secundă pentru tot programul. Când ANAF nu răspunde, răspunsul este 503 `{"error": "unavailable"}`, nu o listă goală. Registrele răspund doar programelor de pe calculator (într-un container, și celor din rețeaua lui), niciodată unei pagini web; `GET /version` anunță `"registers": 1`.

Arhiva: `GET /archive/v1/messages?since=<moment ISO>` dă doar ce s-a arhivat de atunci; fiecare răspuns are `now`, de trimis înapoi ca `since` la următoarea întrebare.

### Cardul de pe alt calculator, în containere (p11-kit)

Calea obișnuită rămâne cea de mai sus: cardul stă pe calculatorul dumneavoastră, iar serverul îi trimite PDF-ul de semnat. Pentru containerele care au nevoie de card ele însele (unul semnează, altul intră în SPV, pe rând), cardul se poate împărți la nivel PKCS#11, nu ca dispozitiv USB:

1. Pe calculatorul cu cardul (macOS: `brew install p11-kit`; Linux: pachetul `p11-kit`), cu driverul cardului:

   ```bash
   p11-kit server -f -n ~/.p11-card.sock --provider /usr/local/lib/libeTPkcs11.dylib "pkcs11:"
   ```

2. Socket-ul ajunge pe serverul Docker prin SSH (doar cât timp conexiunea e deschisă):

   ```bash
   ssh -N -R /run/anaf/card.sock:$HOME/.p11-card.sock utilizator@server
   ```

3. Containerele primesc socket-ul și adresa lui; imaginile au deja clientul p11-kit, pe care DUKIntegrator îl alege singur când `P11_KIT_SERVER_ADDRESS` e setat (sau explicit, cu `library=/usr/local/lib/p11-kit-client.so` într-un `.cfg`):

   ```bash
   docker run -v /run/anaf/card.sock:/run/anaf/card.sock -e P11_KIT_SERVER_ADDRESS=unix:path=/run/anaf/card.sock ghcr.io/incrementalcommunity/easyforme-server
   ```

Pe același Mac, cu Docker Desktop, nu e nevoie de SSH, dar Docker Desktop nu poate da unui container un socket al Mac-ului; trece printr-un port local, cu puntea din program (`card-bridge`, numai pe 127.0.0.1):

```bash
"/Applications/easyforme.app/Contents/MacOS/easyforme" card-bridge tcp:127.0.0.1:7011 unix:$HOME/.p11-card.sock
docker run -e ANAF_CARD_BRIDGE=unix:/tmp/anaf-card.sock=tcp:host.docker.internal:7011 \
           -e P11_KIT_SERVER_ADDRESS=unix:path=/tmp/anaf-card.sock ghcr.io/incrementalcommunity/easyforme-server
```

În container, programul deschide singur socket-ul `/tmp/anaf-card.sock` și îl leagă de portul Mac-ului înainte să atingă cardul. Portul nu are permisiuni ca un fișier: orice program de pe Mac îl poate deschide cât timp puntea rulează, deci porniți-o doar cât e nevoie.

Cardul face o operație o dată, oricâte containere îl folosesc. Cine poate deschide socket-ul poate semna în numele titularului (cu PIN-ul), deci socket-ul rămâne pe serverul Docker, doar pentru containerele care au nevoie de el; oprirea `p11-kit server` sau a conexiunii SSH ia cardul înapoi.

## Configurare

| Variabilă | Implicit | Rol |
| --- | --- | --- |
| `PORT`, `HOST` | `5180`, `127.0.0.1` | Unde ascultă serviciul (nu 5000: pe macOS e ocupat de AirPlay). |
| `ANAF_MIRROR` | primul `lib/catalog.xml` găsit în sus de folderul curent | Mirror-ul ANAF (complet, sau doar `catalog.xml` pentru lazy mirror). |
| `ANAF_CACHE` | folderul de cache al utilizatorului | Unde păstrează pachetul descărcat fișierele aduse de pe ANAF. |
| `ANAF_SOURCES` | `ghcr,anaf` | De unde aduce lazy mirror-ul (și interfața grafică) fișierele lipsă, în ordine: copia de pe GitHub, static.anaf.ro. |
| `ANAF_GHCR_REPO` | `incrementalcommunity/declaratii-anaf-files` | Registrul cu fișierele ca bloburi. |
| `ANAF_OFFLINE` | `false` | `true`: nu aduce fișiere lipsă de pe static.anaf.ro. |
| `ANAF_TOKEN`, `ANAF_TOKEN_SCOPE` | –, `remote` | Token pentru apelurile de pe alte calculatoare; `all` îl cere și local. |
| `ANAF_TLS_KEYSTORE`, `ANAF_TLS_PASSWORD` | – | HTTPS, cu un keystore PKCS#12 sau JKS. |
| `ANAF_ALLOWED_ORIGINS` | – | Paginile web (de pe alte site-uri) care pot folosi serviciul din browser. |
| `ANAF_SIGN_CONFIG` | `DUKIntegrator/config` | Fișierele `.cfg` ale cardurilor. |
| `ANAF_IN_MEMORY` | `true` | `false` lucrează cu fișiere pe disc în loc de memorie. |
| `ANAF_WORKDIR` | folderul temporar al sistemului | Folderul privat al cererilor care nu rulează în memorie. |
| `ANAF_AUTODETECT_MAX` | `60` | Câte versiuni se încearcă la recunoașterea versiunii. |
| `ANAF_LOCK_TIMEOUT` | `120` | Câte secunde așteaptă o cerere la coadă. |
| `ANAF_MAX_UPLOAD_MB` | `64` | Mărimea maximă a unui fișier trimis (și a conținutului unei arhive). |

## Structura proiectului

| Modul | Ce conține |
| --- | --- |
| `mirror` | Sincronizarea cu static.anaf.ro și `catalog.xml`; rulează și singur: `java -jar mirror.jar sync\|verify\|import-history`. |
| `memio` | Fișierele în memorie și rescrierea jar-urilor ANAF. |
| `api` | Serviciul HTTP (serverul HTTP din JDK, un fir virtual pe cerere), pagina web și ajutorul DUKIntegrator. |
| `gui` (folderul `DUKIntegrator`) | Interfața grafică DUKIntegrator 1.4.18.3.3, din sursele publicate de ANAF; [istoricul ei](DUKIntegrator/ISTORIC.md). |
| `lib` | Mirror-ul ANAF și `catalog.xml`. |
| `docker` | Imaginile Docker (mirror, serviciu, lazy), lista de module JDK. |

La rulare nu există alte biblioteci în afara celor ANAF (iText 5.0.4, BouncyCastle 1.45, DecValidation, DecPdf, Validator).

## Dezvoltare

Mirror-ul (`lib/static`, ~3,3 GB) nu este în git. Build-ul aduce singur de pe static.anaf.ro doar ce îi trebuie (manifestul curent și jar-urile comune); `./gradlew updateFromANAF` aduce mirror-ul complet. În git rămân doar `lib/catalog.xml` și `lib/history` (copiile fișierelor suprascrise de ANAF, care nu se mai pot descărca; versiunile istorice complete sunt în imaginea mirror).

```bash
./gradlew build                    # compilare și teste
./gradlew updateFromANAF           # sincronizare cu static.anaf.ro (prima dată ~3,3 GB)
./gradlew updateFromANAF -PanafRecheck   # re-verifică și fișierele istorice
./gradlew verifyAnafMirror         # sha256 pentru tot ce e în lib/
./gradlew :api:jlinkRuntime        # api/build/jre, runtime Java de ~54 MB
./gradlew :gui:installDist         # interfața grafică: DUKIntegrator/build/install/gui/bin/gui
```

Imaginile local:

```bash
./gradlew :api:installDist
docker/build-mirror-image.sh declaratii-anaf-mirror:local
docker build -f docker/service.Dockerfile --build-arg MIRROR=declaratii-anaf-mirror:local -t easyforme-server .
```

Pentru interfața grafică Swing din `gui` este util Apache NetBeans, care deschide formularele `.form` în modul Design.

## Interfața grafică DUKIntegrator pe Mac și Linux

DUKIntegrator-ul oficial ANAF rulează doar pe Windows. Modulul `gui` este aceeași aplicație, versiunea 1.4.18.3.3 (sursele publicate de ANAF plus modificarea din 2021), construită pentru orice sistem. Cel mai simplu e pachetul gata făcut ([Descărcare](#descărcare)); din surse, cu Java 25:

```bash
./gradlew :gui:installDist
cd DUKIntegrator/build/install/gui
bin/gui                     # pe Windows: bin\gui.bat
```

Porniți-o din folderul de instalare: acolo își caută configurarea (`config/`). Din linia de comandă face aceleași lucruri fără fereastră:

```bash
bin/gui -v D112 /cale/D112.xml                        # validare; erorile ajung în D112.xml.err.txt
bin/gui -p D390 /cale/D390.xml                        # validare și PDF, lângă XML
bin/gui -s D112 /cale/D112.xml $ $ 0 $ <pin> gemalto  # validare, PDF și semnare cu cardul
```

Ce e diferit față de varianta oficială:

- **Actualizările automate sunt oprite** (`xurlVersiuni` în `config/config.properties`). Construită din surse, include validatoarele curente găsite în mirror-ul din `lib/`; în pachetele descărcate (sau cu `-PanafBundleForms=false`) le aduce pe fiecare de pe static.anaf.ro când declarația e aleasă prima dată, după lista `config/formulare.txt`.
- **Semnarea cu cardul** are nevoie de driverul PKCS#11 al producătorului, instalat pe calculator; DUKIntegrator îl găsește singur chiar dacă `config/*.cfg` are calea Windows de la ANAF. Semnarea folosește noul API Java pentru PKCS#11, deci merge și pe Java 9+.
- **Ajutorul** (`ajutor.chm`, doar pentru Windows) este disponibil ca HTML la `/ajutor` în serviciu.

## Istoric

Proiectul a pornit în 2016, la un hackathon ținut la TechHub București, spațiul de coworking pentru startup-uri care între timp s-a închis. Problema de atunci: DUKIntegrator, programul ANAF pentru validarea și semnarea declarațiilor, era doar o aplicație grafică pentru Windows, iar cine genera declarații din propriul software avea nevoie de validatoare pe un server. Primul commit, din 17 martie 2016, a adus sursa DUKIntegrator 1.2.13.3.3 publicată de ANAF (arhiva `src_20140505.zip`, încă pe static.anaf.ro) și un serviciu REST mic în jurul validatoarelor; câteva săptămâni mai târziu s-a adăugat distribuția.

Proiectul a trecut de la IncrementalDevelopment la Incremental Community și a fost folosit și dezvoltat mai departe în fork-uri. În 2025, în fork-uri, validatoarele au fost actualizate, modulele `api` și `gui` au fost separate și s-a adăugat încărcarea directă a XML-ului. În decembrie 2026 au venit mirror-ul complet al ce publică ANAF, cu toate versiunile, fișierele doar în memorie, interfața web cu semnare și trecerea la Java 25 fără alte biblioteci; [istoricul interfeței grafice DUKIntegrator](DUKIntegrator/ISTORIC.md) arată de unde vine fiecare versiune a ei.

## Fork-uri

Proiectul are [zece fork-uri](https://github.com/IncrementalCommunity/easyforme-app/forks). Trei au lucru propriu, din care am preluat ce se potrivea:

| Fork | Ce aduce | Preluat aici |
| --- | --- | --- |
| [jemish-virani](https://github.com/jemish-virani/declaratii-anaf) | Validări pe rând (validatoarele ANAF țin stare statică), XML în arhivă ZIP, rute asincrone, notificări la build; descărca și sursa DUKIntegrator din 2014 | Coada de validare, ZIP-urile, sursa din 2014 în mirror |
| [bcsa](https://github.com/bcsa/declaratii-anaf) | Token de acces, CORS restrâns, `robots.txt`, imagine Docker în mai multe etape, validatoare actualizate | Lista de origini permise, `robots.txt` și `X-Robots-Tag`; tokenul și imaginea există aici sub altă formă |
| [Claudiu-PickRide](https://github.com/Claudiu-PickRide/declaratii-anaf) | Generare de PDF-uri în serie din Azure Blob Storage, pentru produsul PickRide | Nimic, e specific acelui produs |

Celelalte fork-uri ([adrian-dks](https://github.com/adrian-dks/declaratii-anaf), [csfercoci](https://github.com/csfercoci/declaratii-anaf), [danniel](https://github.com/danniel/declaratii-anaf), [danymdany](https://github.com/danymdany/declaratii-anaf), [didansan](https://github.com/didansan/declaratii-anaf), [netdava](https://github.com/netdava/declaratii-anaf), [radubalanpro](https://github.com/radubalanpro/declaratii-anaf)) nu au commit-uri în afara celor deja aici.

Alte proiecte înrudite, care nu sunt fork-uri:

| Proiect | Ce aduce | Față de acest proiect |
| --- | --- | --- |
| [mihaikelemen/DUKIntegrator](https://github.com/mihaikelemen/DUKIntegrator) | DUKIntegrator într-o imagine Docker: montați folderul cu XML-uri, dați tipul declarației (`ID`) și primiți PDF-ul; pentru D100, D106, D112, D390 și D394. Pornit de la acest proiect. | Aici: toate declarațiile și versiunile, recunoaștere automată, folder întreg cu `api batch` sau din imagine. |
| [SkipTheDragon/DUKIntegrator-MAC](https://github.com/SkipTheDragon/DUKIntegrator-MAC) | DUKIntegrator 1.4.18.3.3 gata configurat pentru macOS (testat cu SafeNet pe ARM): scripturi `.command` în loc de `.bat`, configurare de card cu driverul SafeNet din `/usr/local/lib/libeTPkcs11.dylib`, validatoarele D112 și D230 incluse. | Aici: aceeași versiune a interfeței, construită pentru orice sistem cu Java 25 (vezi [Interfața grafică pe Mac și Linux](#interfața-grafică-dukintegrator-pe-mac-și-linux)), cu toate declarațiile. |

## Licență

Codul propriu al proiectului (`common/`, `itext-facade/`, `api/`, `mirror/`, `memio/`, `packaging/`, scripturile de build) este **dual-licensed**:

- **Public / Open Source:** sub [GNU Affero General Public License v3.0 (AGPL-3.0)](LICENSE).
- **Licență comercială / alternativă:** disponibilă la cerere prin [alexproca.eu](https://alexproca.eu) pentru organizații care au nevoie de integrare proprietară, redistribuire sau operare ca serviciu fără obligațiile AGPL-3.0 (vezi [LICENSING.md](LICENSING.md)).

Componentele ANAF (`DUKIntegrator/`, validatoarele, generatoarele PDF, `ajutor/` și `iText 5.0.4`) rămân sub licențele lor AGPL-3.0 / ANAF și sunt excluse din build-ul comercial (`-Pedition=commercial`).

## Contribuții

Problemele și propunerile sunt binevenite în [issues](https://github.com/IncrementalCommunity/easyforme-app/issues). Pentru pull request-uri, vezi [CONTRIBUTING.md](CONTRIBUTING.md) (din cauza dublei licențieri, PR-urile necesită semnarea unui CLA).
