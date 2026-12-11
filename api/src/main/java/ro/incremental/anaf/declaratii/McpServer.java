/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * An MCP server (Model Context Protocol), so an AI assistant can help a person fill in a declaration: it asks the
 * questions, calls a tool with the answers, and the tool builds the XML, has ANAF's validator check it and writes the
 * PDF to the documents folder (Folders: ANAF_OUTPUT, the person's choice, else "documente" in the user's easyforme.ro
 * folder). The person uploads that PDF to their SPV.
 *
 *   HTTP   POST /mcp on the running service (Streamable HTTP, JSON answers), same access rules as the rest
 *   stdio  "api mcp" (or "easyforme.ro mcp"): one JSON-RPC message per line, for Claude Desktop and similar clients
 *
 * Tools for natural persons: create_c168 (lease registration) and create_d212_rent (declaratia unica for rent);
 * generic ones for any form: list_forms, form_info, get_schema, get_structure, validate_xml, create_pdf.
 * Only the JDK: JSON-RPC by hand (JsonParser, JsonObject).
 */
final class McpServer {

    static final String PROTOCOL = "2025-06-18";
    private static final DateTimeFormatter RO_DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    private McpServer() {
    }

    // ---------------------------------------------------------------- transports

    /** POST /mcp: one JSON-RPC message (or a batch); a notification gets 202 and no body. */
    static Response http(Request r) throws IOException {
        Object msg;
        try {
            msg = JsonParser.parse(new String(r.body(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            return Response.ok(error(null, -32700, e.getMessage()).toString(), "application/json").build();
        }
        Object answer = dispatch(msg);
        if (answer == null) return Response.status(202).build();
        return Response.ok(answer.toString(), "application/json").header("Mcp-Session-Id", "local").build();
    }

    /** "mcp" on the command line: stdio transport. Logs go to stderr, so stdout carries only the protocol. */
    static void stdio() throws IOException {
        PrintStream protocol = new PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true, StandardCharsets.UTF_8);
        System.setOut(System.err);
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line;
        while ((line = in.readLine()) != null) {
            if (line.isBlank()) continue;
            Object answer;
            try {
                Object msg = JsonParser.parse(line);
                // a tool call goes to the app in the tray when it runs (McpRelay), else it is done here
                answer = msg instanceof JsonObject o && o.optString("method").equals("tools/call") ? McpRelay.forward(o) : null;
                if (answer == null) answer = dispatch(msg);
            } catch (IOException e) {
                answer = error(null, -32700, e.getMessage());
            }
            if (answer != null) {
                protocol.println(answer);
                protocol.flush();
            }
        }
    }

    static Object dispatch(Object msg) {
        if (msg instanceof JsonArray batch) {
            JsonArray out = new JsonArray();
            for (Object m : batch) {
                Object a = handle(m);
                if (a != null) out.add(a);
            }
            return out.isEmpty() ? null : out;
        }
        return handle(msg);
    }

    private static JsonObject handle(Object m) {
        if (!(m instanceof JsonObject msg)) return error(null, -32600, "Cererea nu este un obiect JSON-RPC");
        Object id = msg.get("id");
        String method = msg.optString("method");
        if (method.isEmpty()) return null;   // a response from the client: nothing to do
        JsonObject params = msg.optJSONObject("params");
        if (params == null) params = new JsonObject();
        try {
            JsonObject result = switch (method) {
                case "initialize" -> initialize(params);
                case "ping" -> new JsonObject();
                case "tools/list" -> toolsList();
                case "tools/call" -> toolsCall(params);
                case "resources/list" -> obj("resources", new JsonArray());
                case "prompts/list" -> obj("prompts", new JsonArray());
                default -> {
                    if (id == null) yield null;   // notifications/initialized and other notifications
                    throw new Unknown(method);
                }
            };
            if (id == null) return null;
            JsonObject out = obj("jsonrpc", "2.0");
            out.put("id", id);
            out.put("result", result);
            return out;
        } catch (Unknown e) {
            return error(id, -32601, "Metoda necunoscuta: " + e.getMessage());
        } catch (Exception e) {
            return error(id, -32603, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private static final class Unknown extends Exception {
        Unknown(String m) {
            super(m);
        }
    }

    private static JsonObject error(Object id, int code, String message) {
        JsonObject out = obj("jsonrpc", "2.0");
        out.put("id", id);
        JsonObject e = obj("code", (long) code);
        e.put("message", message);
        out.put("error", e);
        return out;
    }

    private static JsonObject obj(String k, Object v) {
        JsonObject o = new JsonObject();
        o.put(k, v);
        return o;
    }

    // ---------------------------------------------------------------- MCP methods

    private static JsonObject initialize(JsonObject params) {
        JsonObject r = new JsonObject();
        String asked = params.optString("protocolVersion");
        r.put("protocolVersion", asked.isEmpty() ? PROTOCOL : asked);
        r.put("capabilities", obj("tools", obj("listChanged", Boolean.FALSE)));
        JsonObject info = obj("name", "declaratii-anaf");
        info.put("title", "easyforme.ro (declaratii ANAF, cu DUKIntegrator)");
        info.put("version", "1.0");
        r.put("serverInfo", info);
        r.put("instructions", """
                Ajuti o persoana fizica sa completeze declaratii ANAF. Vorbeste in limba romana, simplu, fara jargon fiscal.
                Pentru inregistrarea unui contract de inchiriere foloseste create_c168; pentru declaratia unica a veniturilor \
                din chirii foloseste create_d212_rent. Intreaba pe rand doar ce lipseste (nume, CNP, adrese, date contract, \
                chirie), confirma datele cu persoana inainte de a genera, apoi spune-i unde a fost salvat PDF-ul: il incarca \
                asa cum este in Spatiul Privat Virtual (SPV), fara semnatura electronica. Pentru alte formulare: list_forms, \
                form_info, read_document, get_structure (semnificatia campurilor), get_schema, validate_xml si create_pdf. \
                Fiecare formular se lucreaza intr-o sesiune: la inceput verificati cu form_session_list daca exista una de continuat, altfel \
                deschideti una cu form_session_open, puneti documentele persoanei in folderul sesiunii si notati cu form_session_update ce lipseste. \
                Dupa validare, persoana semneaza si trimite formularul din portalul local (pagina Mesaje SPV); asistentul nu semneaza si nu trimite. \
                Daca persoana are folderul monitorizat pornit (watched_folder_info), XML-ul poate fi pus acolo (submit_to_watched_folder) \
                si rezultatul citit cu watched_folder_result; aplicatia il semneaza automat daca are cardul si PIN-ul. \
                Nu da sfaturi fiscale; sumele si regulile le verifica persoana.""");
        return r;
    }

    private static JsonObject toolsCall(JsonObject params) throws Exception {
        String name = params.optString("name");
        JsonObject args = params.optJSONObject("arguments");
        if (args == null) args = new JsonObject();
        Path sent = McpRelay.unpackFiles(args);   // files that came inside a call relayed from the stdio process
        try {
            String text = switch (name) {
                case "list_forms" -> listForms(args);
                case "form_info" -> formInfo(args);
                case "get_schema" -> getSchema(args);
                case "get_structure" -> getStructure(args);
                case "read_document" -> readDocument(args);
                case "smart_pdf_fields" -> SmartPdf.describe(need(args, "form").toUpperCase(Locale.ROOT), SmartPdf.fields(SmartPdf.pdfOf(need(args, "form").toUpperCase(Locale.ROOT))));
                case "fill_smart_pdf" -> fillSmartPdf(args);
                case "efactura_create" -> efacturaCreate(args);
                case "etransport_info" -> etransportInfo(args);
                case "etransport_check" -> etransportCheck(args);
                case "anaf_test_upload" -> Filing.testUpload(need(args, "kind"), need(args, "cif"), Files.readString(inOutput(need(args, "file"))));
                case "anaf_test_status" -> Filing.testStatus(need(args, "kind"), need(args, "id"));
                case "archive_search" -> archiveSearch(args);
                case "watched_folder_info" -> watchedFolderInfo();
                case "submit_to_watched_folder" -> submitToWatchedFolder(args);
                case "watched_folder_result" -> watchedFolderResult(args);
                case "validate_xml" -> validateXml(args);
                case "create_pdf" -> createPdf(args);
                case "create_c168" -> createC168(args);
                case "create_d212_rent" -> createD212Rent(args);
                case "form_session_open" -> sessionOpen(args);
                case "form_session_update" -> sessionUpdate(args);
                case "form_session_list" -> sessionList(args);
                default -> throw new IllegalArgumentException("Unealta necunoscuta: " + name);
            };
            return toolResult(text, false);
        } catch (IllegalArgumentException | IOException e) {
            return toolResult(e.getMessage(), true);
        } catch (java.sql.SQLException e) {
            return toolResult("Baza de date a arhivei nu poate fi folosita acum (deschisa in alt program?): " + e.getMessage(), true);
        } finally {
            if (sent != null) Folders.deleteTree(sent);
        }
    }

    private static JsonObject toolResult(String text, boolean isError) {
        JsonObject c = obj("type", "text");
        c.put("text", text);
        JsonObject r = obj("content", new JsonArray().put(c));
        r.put("isError", isError);
        return r;
    }

    // ---------------------------------------------------------------- tool list

    private static JsonObject toolsList() {
        JsonArray tools = new JsonArray();
        tools.add(tool("list_forms", "Formulare ANAF disponibile",
                "Lista formularelor ANAF (cod si versiunea curenta). Optional filtreaza dupa text, de exemplu \"212\".",
                props(p("filter", "string", "Text cautat in codul formularului (optional)")), List.of()));
        tools.add(tool("form_info", "Detalii formular",
                "Versiunea curenta a unui formular, daca PDF-ul cere o arhiva ZIP atasata si documentele ANAF (schema XSD, structura, PDF inteligent, soft J).",
                props(p("form", "string", "Codul formularului, de exemplu D212 sau C168")), List.of("form")));
        tools.add(tool("get_schema", "Schema XSD",
                "Schema XSD publicata de ANAF pentru formular (cea mai noua de pe pagina lui). Arata elementele si atributele XML-ului.",
                props(p("form", "string", "Codul formularului")), List.of("form")));
        tools.add(tool("get_structure", "Structura si regulile campurilor",
                "Textul documentului ANAF de structura (anexa de validari): ce inseamna fiecare camp si regulile verificate. Lung: foloseste 'find' pentru a primi doar fragmentele care contin un cuvant.",
                props(p("form", "string", "Codul formularului"), p("find", "string", "Optional: doar paragrafele care contin acest text, de exemplu un nume de atribut")),
                List.of("form")));
        tools.add(tool("read_document", "Documentele ANAF ale formularului",
                "Fara 'name': lista documentelor pe care mirror-ul le are pentru formular (instructiuni, structura, schema XSD, PDF inteligent, soft J, istoricul versiunilor). "
                        + "Cu 'name': continutul documentului ca text (PDF-urile convertite in text, XSD/TXT/HTML ca atare, arhivele ca lista de fisiere). 'find' intoarce doar fragmentele cu un cuvant.",
                props(p("form", "string", "Codul formularului"), p("name", "string", "Optional: numele documentului din lista, sau 'istoric'"),
                        p("find", "string", "Optional: doar fragmentele care contin acest text")), List.of("form")));
        tools.add(tool("validate_xml", "Validare XML",
                "Valideaza un XML de declaratie cu validatorul ANAF (declaratia si versiunea se recunosc din XML) si intoarce raportul.",
                props(p("xml", "string", "Continutul XML"), p("form", "string", "Optional: codul formularului")), List.of("xml")));
        tools.add(tool("create_pdf", "PDF din XML",
                "Valideaza XML-ul si, daca nu are erori, scrie PDF-ul inteligent in folderul de iesire. 'attachments': fisiere de pe disc puse intr-o arhiva ZIP atasata la PDF (de exemplu contractul la C168).",
                props(p("xml", "string", "Continutul XML"), p("form", "string", "Optional: codul formularului"),
                        arr("attachments", "Optional: cai catre fisiere de atasat (PDF, JPG...) sau o arhiva .zip"),
                        p("file_name", "string", "Optional: numele PDF-ului, fara cale"),
                        p("session", "string", "Optional: sesiunea deschisa cu form_session_open (id sau nume); fara ea se deschide una noua")), List.of("xml")));

        tools.add(tool("form_session_open", "Deschide o sesiune pentru un formular",
                "Incepe lucrul la un formular (de exemplu C168 sau D212). Sesiunea se pastreaza in baza de date si apare in portalul local, pagina Mesaje SPV, ca ciorna; poate astepta zile "
                        + "pana cand persoana aduce ce lipseste, iar intre timp se pot lucra alte formulare. Se creeaza si un folder cu numele sesiunii, pentru documentele din care se completeaza "
                        + "formularul (contractul pentru C168, dovezile de venit pentru declaratia unica). Deschideti sesiunea de la prima intrebare, nu abia la final.",
                props(p("form", "string", "Codul formularului, de exemplu C168"), p("name", "string", "Optional: numele sesiunii si al fisierelor, de exemplu C168_Popescu_2026"),
                        p("cif", "string", "Optional: CNP-ul sau codul fiscal al contribuabilului"), p("title", "string", "Optional: pe scurt, despre ce este"),
                        p("notes", "string", "Optional: ce lipseste inca")), List.of("form")));
        tools.add(tool("form_session_update", "Actualizeaza o sesiune",
                "Noteaza ce lipseste inca ('notes', text gol cand nu mai lipseste nimic), titlul, codul fiscal, sau XML-ul de pana acum. Un XML nou readuce sesiunea la ciorna.",
                props(p("session", "string", "Id-ul sau numele sesiunii"), p("notes", "string", "Ce lipseste inca"), p("title", "string", "Titlul"),
                        p("cif", "string", "CNP-ul sau codul fiscal"), p("xml", "string", "XML-ul de pana acum")), List.of("session")));
        tools.add(tool("form_session_list", "Sesiunile de formulare",
                "Sesiunile deschise si starea lor: draft (in lucru), validated (PDF creat), signed (semnat), sent (trimis la ANAF). Verificati la inceputul unei conversatii daca exista o sesiune de continuat.",
                props(p("status", "string", "Optional: draft, validated, signed sau sent")), List.of()));

        // forms ANAF publishes only as a smart PDF (Z015, Z017...)
        tools.add(tool("smart_pdf_fields", "Campurile PDF-ului inteligent",
                "Pentru un formular fara validator (doar PDF inteligent, de exemplu Z017): ce camp al PDF-ului da fiecare atribut XML, tipul, eticheta si valorile permise, "
                        + "citite din scriptul PDF-ului (fnXML). Folositi-le cu fill_smart_pdf; regulile sunt in read_document (anexa de validari).",
                props(p("form", "string", "Codul formularului, de exemplu Z017")), List.of("form")));
        tools.add(tool("fill_smart_pdf", "Completeaza PDF-ul inteligent",
                "Completeaza PDF-ul inteligent ANAF al formularului cu valorile date (pe numele atributelor XML din smart_pdf_fields, sau pe calea campului pentru campurile pe care scriptul le combina) "
                        + "si il salveaza in folderul de iesire. Persoana il deschide in Adobe Reader, verifica, apasa Validare (care ataseaza XML-ul si cere arhiva ZIP daca formularul o cere) si il depune.",
                props(p("form", "string", "Codul formularului"),
                        o("values", "Valorile: atribut XML (sau cale de camp) -> valoare; datele ca zz.ll.aaaa", props()),
                        p("file_name", "string", "Optional: numele PDF-ului")), List.of("form", "values")));

        // documents that go straight to ANAF's systems: e-invoices and transport notifications (Filing)
        JsonObject party = props(p("name", "string", "Denumirea"), p("cif", "string", "Codul fiscal; cu RO in fata daca e platitor de TVA"),
                p("registration", "string", "Optional: numarul de la registrul comertului (J40/...)"), p("street", "string", "Strada si numarul"),
                p("city", "string", "Localitatea; pentru Bucuresti: SECTOR1 ... SECTOR6"), p("county", "string", "Judetul ca RO-XX (RO-B Bucuresti, RO-CJ Cluj...)"),
                p("country", "string", "Optional: tara, implicit RO"));
        tools.add(tool("efactura_create", "e-Factura: creeaza factura (XML)",
                "Construieste o factura electronica in formatul RO e-Factura (UBL, CIUS-RO) din datele date si o salveaza in folderul de iesire. Nu o trimite la ANAF. "
                        + "Intrebati pe rand ce lipseste (furnizor, cumparator, numar, data, linii), confirmati totalurile cu persoana. Calculeaza valorile si TVA-ul pe cote.",
                props(p("number", "string", "Numarul facturii"), p("issue_date", "string", "Data emiterii, zz.ll.aaaa"), p("due_date", "string", "Optional: scadenta, zz.ll.aaaa"),
                        p("currency", "string", "Optional: moneda, implicit RON"), o("supplier", "Furnizorul (cel care emite)", party), o("customer", "Cumparatorul", party),
                        arrObj("lines", "Liniile facturii", props(p("name", "string", "Denumirea produsului sau serviciului"), p("quantity", "number", "Cantitatea"),
                                p("unit", "string", "Optional: unitatea de masura UN/ECE (H87 bucata, HUR ora, KGM kg, MON luna), implicit H87"),
                                p("price", "number", "Pretul unitar fara TVA"), p("vat_percent", "number", "Cota de TVA in procente (implicit 21)"),
                                p("vat_category", "string", "Optional: categoria TVA (S standard, Z cota zero, E scutit, AE taxare inversa, O neplatitor)"))),
                        p("note", "string", "Optional: o mentiune"), p("iban", "string", "Optional: contul in care se plateste"), p("file_name", "string", "Optional: numele fisierului XML")),
                List.of("number", "issue_date", "supplier", "customer", "lines")));
        tools.add(tool("etransport_info", "e-Transport: schema si exemple",
                "Schema XSD a notificarii RO e-Transport (v2) si exemplele ANAF (notificare, corectie, stergere, confirmare). Cititi-le inainte de a scrie XML-ul unei notificari; "
                        + "apoi verificati-l cu etransport_check. 'part': schema, notificare (transport national), notificare_aic (achizitie intracomunitara), corectie, stergere, confirmare sau modificare_vehicul; 'find' cauta in schema.",
                props(p("part", "string", "schema (implicit), notificare, notificare_aic, corectie, stergere, confirmare, modificare_vehicul"), p("find", "string", "Optional: text cautat in schema")), List.of()));
        tools.add(tool("etransport_check", "e-Transport: verifica si salveaza XML-ul",
                "Verifica XML-ul unei notificari e-Transport fata de schema ANAF v2 si, daca e bun, il salveaza in folderul de iesire. Nu il trimite la ANAF.",
                props(p("xml", "string", "XML-ul notificarii"), p("file_name", "string", "Optional: numele fisierului")), List.of("xml")));
        tools.add(tool("anaf_test_upload", "Incarca in mediul de TEST ANAF",
                "Incarca o factura (kind=efactura) sau o notificare de transport (kind=etransport) in mediul de TEST al ANAF, cu certificatul de pe card. "
                        + "Nu are efect fiscal, dar pleaca la ANAF: cereti acordul persoanei inainte de fiecare incarcare. In productie nu se poate incarca de aici.",
                props(p("kind", "string", "efactura sau etransport"), p("cif", "string", "Codul fiscal al celui care depune, numeric, fara RO"),
                        p("file", "string", "Calea XML-ului creat cu efactura_create sau etransport_check")), List.of("kind", "cif", "file")));
        tools.add(tool("anaf_test_status", "Starea unei incarcari de test",
                "Starea unei incarcari facute cu anaf_test_upload, dupa id_incarcare din raspunsul ANAF.",
                props(p("kind", "string", "efactura sau etransport"), p("id", "string", "id_incarcare")), List.of("kind", "id")));
        tools.add(tool("archive_search", "Arhiva locala: mesaje SPV si facturi electronice",
                "Cauta in arhiva locala a mesajelor SPV si a facturilor electronice primite (numar, furnizor, cumparator, total pentru facturi). Nu contacteaza ANAF.",
                props(p("source", "string", "Optional: spv sau efactura"), p("q", "string", "Optional: text cautat in detalii"), p("cif", "string", "Optional: CIF"),
                        p("page", "number", "Optional: pagina, de la 0")), List.of()));

        // the tray app's watched folder
        tools.add(tool("watched_folder_info", "Folderul monitorizat",
                "Unde este folderul monitorizat de aplicatia easyforme.ro din tray, daca e pornit, daca semnarea automata are un card ales, si regulile: "
                        + "nume.xml (cu nume.zip alaturi pentru atasamente) devine nume.pdf sau nume-semnat.pdf plus nume.ok.txt, ori nume.err.txt cu motivul. "
                        + "O cale alternativa la create_pdf: XML-ul se scrie in folder (submit_to_watched_folder sau cu uneltele de fisiere ale asistentului) si se asteapta rezultatul.",
                props(), List.of()));
        tools.add(tool("submit_to_watched_folder", "Pune un XML in folderul monitorizat",
                "Scrie XML-ul (si optional fisierele de atasat, ca arhiva nume.zip) in folderul monitorizat, eventual intr-un subfolder; aplicatia din tray il prelucreaza in cateva secunde. "
                        + "Rezultatul se citeste cu watched_folder_result. Nu suprascrie o declaratie cu acelasi nume deja prelucrata (stergeti intai nume.ok.txt/nume.err.txt).",
                props(p("name", "string", "Numele declaratiei, fara extensie, de exemplu test1_168"), p("xml", "string", "Continutul XML"),
                        p("subfolder", "string", "Optional: subfolderul, de exemplu 2025/chirii"),
                        arr("attachments", "Optional: cai catre fisiere de atasat (puse in nume.zip) sau o arhiva .zip")), List.of("name", "xml")));
        tools.add(tool("watched_folder_result", "Rezultatul din folderul monitorizat",
                "Starea unei declaratii puse in folderul monitorizat: in asteptare, gata (PDF-ul si raportul din nume.ok.txt) sau respinsa (motivul din nume.err.txt). Intrebati din nou dupa cateva secunde daca e in asteptare.",
                props(p("name", "string", "Numele declaratiei, fara extensie"), p("subfolder", "string", "Optional: subfolderul")), List.of("name")));

        // C168
        JsonObject person = props(
                p("last_name", "string", "Numele de familie"), p("first_name", "string", "Prenumele"),
                p("cnp", "string", "CNP-ul (13 cifre)"), address(), p("phone", "string", "Optional: telefon (doar cifre)"),
                p("email", "string", "Optional: e-mail"));
        JsonObject tenant = props(p("name", "string", "Numele si prenumele chiriasului, sau denumirea firmei"),
                p("cnp_or_cif", "string", "Optional: CNP-ul sau CIF-ul chiriasului"), address());
        tools.add(tool("create_c168", "C168: inregistrarea contractului de inchiriere",
                "Pentru proprietarul persoana fizica (rezident) care inregistreaza la ANAF un contract de inchiriere a unei locuinte, in 30 de zile de la semnare. "
                        + "Pentru un act aditional folositi 'amendment', pentru incetare 'termination', pentru o cerere care corecteaza una depusa 'correction': true. "
                        + "Construieste XML-ul C168, il valideaza, pune contractul scanat intr-o arhiva ZIP atasata si scrie PDF-ul de incarcat in SPV. "
                        + "Adresele: judet = codul judetului din nomenclatorul ANAF (Alba 1 ... Bucuresti = 40, cu sectorul in localitate, de exemplu 'Bucuresti Sector 2'); codurile localitatii si strazii sunt optionale: pentru proprietar, unde ANAF le cere, se cauta dupa nume in nomenclatorul ANAF (webnom.anaf.ro); cele gasite si cele negasite (completate cu 0) apar in raspuns si trebuie aratate persoanei.",
                props(o("landlord", "Proprietarul (cel care depune)", person),
                        o("contract", "Contractul", props(p("number", "string", "Numarul contractului"), p("date", "string", "Data semnarii, zz.ll.aaaa"),
                                p("start", "string", "Inceputul inchirierii, zz.ll.aaaa"), p("end", "string", "Sfarsitul inchirierii, zz.ll.aaaa (optional)"),
                                p("monthly_rent", "number", "Chiria lunara, numar intreg"), p("currency", "string", "Moneda: RON, EUR... (implicit RON)"),
                                o("property_address", "Adresa locuintei inchiriate", addressProps()))),
                        arrObj("tenants", "Chiriasii", tenant),
                        arr("contract_files", "Cai catre contractul scanat (PDF, JPG...) sau o arhiva .zip cu el"),
                        p("session", "string", "Optional: sesiunea deschisa cu form_session_open (id sau nume)"),
                        p("year", "number", "Optional: anul depunerii (implicit anul datei contractului)"),
                        p("correction", "boolean", "Optional: true pentru o cerere rectificativa (corecteaza un C168 depus deja pentru acelasi contract)"),
                        o("amendment", "Optional: un act aditional care modifica contractul (alta chirie sau alta perioada)", props(
                                p("number", "string", "Numarul actului aditional"), p("date", "string", "Data actului aditional, zz.ll.aaaa"),
                                p("start", "string", "De cand se aplica, zz.ll.aaaa"), p("end", "string", "Optional: pana cand, zz.ll.aaaa"),
                                p("monthly_rent", "number", "Noua chirie lunara"), p("currency", "string", "Moneda noii chirii (implicit cea din contract)"))),
                        o("termination", "Optional: incetarea contractului (nu impreuna cu amendment)", props(
                                p("number", "string", "Numarul documentului de incetare"), p("date", "string", "Data documentului, zz.ll.aaaa"),
                                p("start", "string", "Data incetarii, zz.ll.aaaa"), p("reason", "string", "Optional: motivul")))),
                List.of("landlord", "contract", "tenants", "contract_files")));

        // D212 rent
        tools.add(tool("create_d212_rent", "D212: declaratia unica pentru chirii",
                "Pentru persoana fizica rezidenta care a incasat chirie dintr-o locuinta inchiriata unei persoane fizice. Calculeaza venitul net (venit brut minus 20% cheltuieli forfetare) si impozitul de 10%, "
                        + "construieste XML-ul D212 pentru anul veniturilor, il valideaza si scrie PDF-ul de incarcat in SPV. Nu acopera CASS: daca venitul net total depaseste 6 salarii minime, raspunde ca e nevoie de declaratia completa.",
                props(p("session", "string", "Optional: sesiunea deschisa cu form_session_open (id sau nume)"), p("year", "number", "Anul in care s-au incasat chiriile, de exemplu 2025"),
                        p("last_name", "string", "Numele de familie"), p("first_name", "string", "Prenumele"), p("cnp", "string", "CNP-ul"),
                        p("address", "string", "Adresa de domiciliu, intr-un singur rand"), p("phone", "string", "Optional: telefon"), p("email", "string", "Optional: e-mail"),
                        arrObj("rentals", "Cate o intrare pentru fiecare contract", props(
                                p("property_address", "string", "Adresa locuintei inchiriate"),
                                p("monthly_rent", "number", "Chiria lunara in lei (sau gross_income)"),
                                p("months", "number", "Cate luni s-a incasat chiria in anul respectiv"),
                                p("gross_income", "number", "Optional: venitul brut total din acest contract in an, daca nu e chirie lunara x luni"),
                                p("start", "string", "Optional: de cand, zz.ll.aaaa (implicit 01.01.an)"),
                                p("end", "string", "Optional: pana cand, zz.ll.aaaa (implicit 31.12.an)")))),
                List.of("year", "last_name", "first_name", "cnp", "address", "rentals")));
        return obj("tools", tools);
    }

    private static JsonObject tool(String name, String title, String description, JsonObject properties, List<String> required) {
        JsonObject t = obj("name", name);
        t.put("title", title);
        t.put("description", description);
        JsonObject schema = obj("type", "object");
        schema.put("properties", properties);
        if (!required.isEmpty()) schema.put("required", new JsonArray(required));
        t.put("inputSchema", schema);
        return t;
    }

    private static Map.Entry<String, JsonObject> p(String name, String type, String description) {
        JsonObject o = obj("type", type);
        o.put("description", description);
        return Map.entry(name, o);
    }

    private static Map.Entry<String, JsonObject> arr(String name, String description) {
        JsonObject o = obj("type", "array");
        o.put("items", obj("type", "string"));
        o.put("description", description);
        return Map.entry(name, o);
    }

    private static Map.Entry<String, JsonObject> o(String name, String description, JsonObject properties) {
        JsonObject o = obj("type", "object");
        o.put("description", description);
        o.put("properties", properties);
        return Map.entry(name, o);
    }

    private static Map.Entry<String, JsonObject> arrObj(String name, String description, JsonObject properties) {
        JsonObject item = obj("type", "object");
        item.put("properties", properties);
        JsonObject o = obj("type", "array");
        o.put("items", item);
        o.put("description", description);
        return Map.entry(name, o);
    }

    @SafeVarargs
    private static JsonObject props(Map.Entry<String, JsonObject>... entries) {
        JsonObject o = new JsonObject();
        for (Map.Entry<String, JsonObject> e : entries) o.put(e.getKey(), e.getValue());
        return o;
    }

    private static Map.Entry<String, JsonObject> address() {
        return o("address", "Adresa in Romania", addressProps());
    }

    private static JsonObject addressProps() {
        return props(
                p("county_code", "number", "Codul judetului din nomenclatorul ANAF (Bucuresti = 40; sectorul se scrie in localitate)"),
                p("locality", "string", "Localitatea"), p("street", "string", "Strada"), p("number", "string", "Numarul"),
                p("details", "string", "Optional: bloc, scara, etaj, apartament"), p("postal_code", "string", "Optional: cod postal"),
                p("locality_code", "number", "Optional: codul localitatii din nomenclatorul ANAF (altfel se cauta dupa nume)"), p("street_code", "number", "Optional: codul strazii din nomenclatorul ANAF (altfel se cauta dupa nume)"));
    }

    // ---------------------------------------------------------------- generic tools

    private static String listForms(JsonObject a) {
        String filter = a.optString("filter").toUpperCase(Locale.ROOT);
        StringBuilder b = new StringBuilder();
        int n = 0;
        for (String form : FormRegistry.get().forms()) {
            if (!filter.isEmpty() && !form.toUpperCase(Locale.ROOT).contains(filter)) continue;
            FormRegistry.Version v = FormRegistry.get().find(form, "latest");
            b.append(form).append(v == null ? "" : " (" + v.id + ")").append('\n');
            n++;
        }
        StringBuilder pdfOnly = new StringBuilder();
        for (var e : FormRegistry.get().pdfOnlyForms().entrySet()) {
            if (filter.isEmpty() || e.getKey().contains(filter)) pdfOnly.append(e.getKey()).append(" (doar PDF inteligent)\n");
        }
        if (n == 0 && pdfOnly.length() == 0) return "Niciun formular nu contine \"" + filter + "\"";
        return n + " formulare cu validator:\n" + b + (pdfOnly.length() == 0 ? "" : "\nFormulare fara validator, doar ca PDF inteligent (form_info, read_document, fill_smart_pdf):\n" + pdfOnly);
    }

    private static String need(JsonObject a, String key) {
        String v = a.optString(key).trim();
        if (v.isEmpty() || v.equals("null")) throw new IllegalArgumentException("Lipseste '" + key + "'");
        return v;
    }

    private static String formInfo(JsonObject a) {
        String form = need(a, "form").toUpperCase(Locale.ROOT);
        FormRegistry.Version v = FormRegistry.get().find(form, "latest");
        JsonArray docs = FormRegistry.get().documents(form);
        if (v == null && docs.isEmpty()) throw new IllegalArgumentException("Formular necunoscut: " + form);
        StringBuilder b = new StringBuilder();
        if (v == null) {
            b.append(form).append(": ANAF il publica doar ca PDF inteligent (soft A), fara validator Java, deci DUKIntegrator nu il poate valida. ")
                    .append("Unealta fill_smart_pdf completeaza PDF-ul inteligent cu datele; persoana il deschide in Adobe Reader, apasa Validare, ataseaza ce cere formularul si il depune.\n");
        } else {
            int zip = FormsWebService.zipOption(v);
            b.append(form).append(", versiunea curenta ").append(v.id).append('\n');
            b.append("Arhiva ZIP la PDF: ").append(zip < 0 ? "nu se ataseaza" : zip == 0 ? "optionala" : "obligatorie").append('\n');
        }
        b.append("Documente ANAF (cele mai noi primele):\n");
        for (Object d : FormRegistry.get().documents(form)) {
            JsonObject o = (JsonObject) d;
            b.append("- ").append(o.optString("kind")).append(": ").append(o.optString("name"))
                    .append(" (https://static.anaf.ro/").append(o.optString("path").replaceFirst("^/anaf/", "")).append(")\n");
        }
        return b.toString();
    }

    /** The newest document of the form of this kind (schema, anexa...), as a file in the mirror. */
    private static File document(String form, String kind) {
        for (Object d : FormRegistry.get().documents(form)) {
            JsonObject o = (JsonObject) d;
            if (!o.optString("kind").equals(kind)) continue;
            File f = FormRegistry.get().file(o.optString("path").replaceFirst("^/anaf/", ""));
            if (f != null) return f;
        }
        throw new IllegalArgumentException("Nu gasesc documentul (" + kind + ") pentru " + form);
    }

    private static String getSchema(JsonObject a) throws IOException {
        String form = need(a, "form").toUpperCase(Locale.ROOT);
        File f = document(form, "schema");
        String xsd = Files.readString(f.toPath(), StandardCharsets.UTF_8);
        // annotations are long and repeat the structure document: keep the elements and their types
        return f.getName() + ":\n" + xsd.replaceAll("(?s)<xs:annotation>.*?</xs:annotation>", "");
    }

    private static String getStructure(JsonObject a) throws IOException {
        String form = need(a, "form").toUpperCase(Locale.ROOT);
        File f = null;
        for (Object d : FormRegistry.get().documents(form)) {
            JsonObject o = (JsonObject) d;
            if (o.optString("kind").equals("anexa") && o.optString("name").toLowerCase(Locale.ROOT).startsWith("structura")) {
                f = FormRegistry.get().file(o.optString("path").replaceFirst("^/anaf/", ""));
                if (f != null) break;
            }
        }
        if (f == null) f = document(form, "anexa");
        return excerpt(f.getName(), pdfText(f), a.optString("find").trim());
    }

    private static String readDocument(JsonObject a) throws IOException {
        String form = need(a, "form").toUpperCase(Locale.ROOT);
        JsonArray docs = FormRegistry.get().documents(form);
        if (FormRegistry.get().versions(form).isEmpty() && docs.isEmpty()) throw new IllegalArgumentException("Formular necunoscut: " + form);
        String history = historyPath(form);
        String name = blankToNull(a.optString("name"));
        if (name == null) {
            StringBuilder b = new StringBuilder("Documentele pentru " + form + " (cele mai noi primele; cititi unul cu 'name'):\n");
            for (Object d : docs) {
                JsonObject o = (JsonObject) d;
                b.append("- ").append(o.optString("name")).append(" [").append(o.optString("kind")).append("]")
                        .append(o.has("labels") ? " " + o.get("labels") : "").append(o.has("lastModified") ? ", " + o.optString("lastModified") : "").append('\n');
            }
            if (history != null) b.append("- istoric [istoricul versiunilor validatorului si al PDF-ului]\n");
            return b.toString();
        }
        String path = null;
        if (name.equalsIgnoreCase("istoric")) path = history;
        for (Object d : docs) {
            JsonObject o = (JsonObject) d;
            if (path == null && o.optString("name").equalsIgnoreCase(name)) path = o.optString("path").replaceFirst("^/anaf/", "");
        }
        if (path == null) throw new IllegalArgumentException("Nu exista documentul " + name + " pentru " + form + " (vedeti lista fara 'name')");
        File f = FormRegistry.get().file(path);
        if (f == null) throw new IllegalArgumentException("Documentul " + name + " nu poate fi adus acum");
        String lower = f.getName().toLowerCase(Locale.ROOT);
        String text;
        if (lower.endsWith(".pdf")) text = pdfText(f);
        else if (lower.endsWith(".zip")) {
            StringBuilder b = new StringBuilder("Arhiva contine:\n");
            try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(f)) {
                z.stream().forEach(e -> b.append("- ").append(e.getName()).append(" (").append(e.getSize()).append(" octeti)\n"));
            }
            text = b.toString();
        } else {
            byte[] bytes = Files.readAllBytes(f.toPath());
            String t = new String(bytes, StandardCharsets.UTF_8);
            if (t.contains("\uFFFD")) t = new String(bytes, java.nio.charset.Charset.forName("windows-1250"));
            if (lower.endsWith(".htm") || lower.endsWith(".html")) t = t.replaceAll("(?s)<(script|style).*?</\\1>", "").replaceAll("<[^>]+>", " ").replaceAll("[ \t]+", " ");
            if (lower.endsWith(".xsd")) t = t.replaceAll("(?s)<xs:annotation>.*?</xs:annotation>", "");
            text = t;
        }
        return excerpt(f.getName(), text, a.optString("find").trim());
    }

    private static String historyPath(String form) {
        try {
            for (var c : FormRegistry.get().catalog().current.values()) if (c.name().equalsIgnoreCase(form)) return c.history();
        } catch (RuntimeException ignored) {
            // no current entry
        }
        return null;
    }

    private static String pdfText(File f) throws IOException {
        try (var doc = org.apache.pdfbox.Loader.loadPDF(f)) {
            return new org.apache.pdfbox.text.PDFTextStripper().getText(doc);
        }
    }

    /** The whole text (up to 60,000 characters), or with find only the passages around each match. */
    private static String excerpt(String name, String all, String find) {
        if (find.isEmpty()) {
            return name + " (" + all.length() + " caractere):\n" + (all.length() > 60000 ? all.substring(0, 60000) + "\n[...] (folositi 'find')" : all);
        }
        StringBuilder out = new StringBuilder(name + ", fragmente cu \"" + find + "\":\n");
        String[] lines = all.split("\n");
        int hits = 0, shownUpTo = -1;
        for (int i = 0; i < lines.length && hits < 40; i++) {
            if (!lines[i].toLowerCase(Locale.ROOT).contains(find.toLowerCase(Locale.ROOT))) continue;
            hits++;
            int from = Math.max(shownUpTo + 1, i - 3), to = Math.min(lines.length - 1, i + 8);
            if (from > shownUpTo + 1 && shownUpTo >= 0) out.append("----\n");
            for (int j = from; j <= to; j++) out.append(lines[j]).append('\n');
            shownUpTo = Math.max(shownUpTo, to);
        }
        return hits == 0 ? "Textul \"" + find + "\" nu apare in " + name : out.toString();
    }

    // ---------------------------------------------------------------- watched folder

    private static FolderWatcher watcherSettings() {
        return new FolderWatcher(msg -> { });   // reads monitorizare.properties; starts nothing
    }

    private static String watchedFolderInfo() {
        FolderWatcher w = watcherSettings();
        File f = w.folder();
        return "Folder monitorizat: " + f.getAbsolutePath() + " (persoana il poate muta din tray > Folder monitorizat > Schimba locatia)\n"
                + "Pornit: " + (w.active() ? "da" : "nu (persoana il porneste din tray > Folder monitorizat > Activ; pana atunci folositi create_pdf)") + "\n"
                + "Semnare automata: " + (w.card() == null ? "nu" : "cardul " + w.card() + ", daca PIN-ul a fost dat in aplicatie (altfel PDF nesemnat)") + "\n\n"
                + "Reguli (si in subfoldere):\n"
                + "- nume.xml, cu nume.zip alaturi daca trebuie atasat ceva (contractul la C168)\n"
                + "- rezultat in cateva secunde: nume.pdf (nume-semnat.pdf cu semnarea automata) si nume.ok.txt, sau nume.err.txt cu motivul\n"
                + "- nume.ok.txt / nume.err.txt arata ca declaratia a fost prelucrata; stergeti-l ca sa fie prelucrata din nou\n"
                + "- fisierul e luat abia dupa ce nu se mai schimba cateva secunde\n"
                + "Pentru documentatie (read_document, get_structure, get_schema) si validare rapida (validate_xml) folositi in continuare serviciul.";
    }

    private static Path watchedDir(JsonObject a) {
        Path dir = watcherSettings().folder().toPath();
        String sub = blankToNull(a.optString("subfolder"));
        if (sub != null) {
            Path s = dir.resolve(sub).normalize();
            if (!s.startsWith(dir.normalize())) throw new IllegalArgumentException("Subfolderul trebuie sa fie in folderul monitorizat");
            dir = s;
        }
        return dir;
    }

    private static String safeName(JsonObject a) {
        String name = need(a, "name").replaceAll("(?i)\\.xml$", "");
        if (!name.matches("[A-Za-z0-9._ -]+") || name.startsWith(".")) throw new IllegalArgumentException("Nume nepermis: " + name + " (litere, cifre, . _ - si spatiu)");
        return name;
    }

    private static String submitToWatchedFolder(JsonObject a) throws IOException {
        FolderWatcher w = watcherSettings();
        Path dir = watchedDir(a);
        String name = safeName(a);
        Files.createDirectories(dir);
        Path xml = dir.resolve(name + ".xml");
        if (Files.exists(dir.resolve(name + ".ok.txt")) || Files.exists(dir.resolve(name + ".err.txt"))) {
            throw new IllegalArgumentException(name + " a fost deja prelucrata in " + dir + "; alegeti alt nume sau stergeti " + name + ".ok.txt / " + name + ".err.txt");
        }
        List<String> files = strings(a.get("attachments"));
        if (!files.isEmpty()) {
            Path zip = dir.resolve(name + ".zip");
            if (files.size() == 1 && files.get(0).toLowerCase(Locale.ROOT).endsWith(".zip")) {
                Files.copy(existing(files.get(0)).toPath(), zip, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } else {
                File tmp = zipOf(files);
                try {
                    Files.copy(tmp.toPath(), zip, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    FormsWebService.deleteTemp(tmp);
                }
            }
        }
        // written under another name and renamed, so the watcher never sees half a file
        Path tmp = dir.resolve("." + name + ".xml.part");
        Files.writeString(tmp, need(a, "xml"), StandardCharsets.UTF_8);
        Files.move(tmp, xml, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        return "Scris: " + xml + (files.isEmpty() ? "" : "\nAtasamente: " + dir.resolve(name + ".zip"))
                + (w.active() ? "\nAplicatia il prelucreaza in cateva secunde; verificati cu watched_folder_result."
                : "\nAtentie: monitorizarea nu este pornita (tray > Folder monitorizat > Activ); pana atunci nu se intampla nimic.");
    }

    private static String watchedFolderResult(JsonObject a) throws IOException {
        Path dir = watchedDir(a);
        String name = safeName(a);
        Path ok = dir.resolve(name + ".ok.txt"), err = dir.resolve(name + ".err.txt");
        if (Files.exists(err)) return "RESPINSA: " + err + "\n" + Files.readString(err, StandardCharsets.UTF_8);
        if (Files.exists(ok)) {
            Path signed = dir.resolve(name + "-semnat.pdf"), pdf = dir.resolve(name + ".pdf");
            return "GATA: " + (Files.exists(signed) ? signed : pdf) + "\n" + Files.readString(ok, StandardCharsets.UTF_8);
        }
        if (!Files.exists(dir.resolve(name + ".xml"))) return "Nu exista " + dir.resolve(name + ".xml");
        return "IN ASTEPTARE: " + dir.resolve(name + ".xml") + " nu a fost inca prelucrat"
                + (watcherSettings().active() ? "; intrebati din nou in cateva secunde." : "; monitorizarea nu este pornita (tray > Folder monitorizat > Activ).");
    }

    private static String fillSmartPdf(JsonObject a) throws IOException {
        String form = need(a, "form").toUpperCase(Locale.ROOT);
        File pdf = SmartPdf.pdfOf(form);
        java.util.Map<String, Object> values = new java.util.LinkedHashMap<>();
        if (a.get("values") instanceof JsonObject v) for (var e : v.entrySet()) if (e.getValue() != null) values.put(e.getKey(), plain(e.getValue()));
        if (values.isEmpty()) throw new IllegalArgumentException("Lipsesc valorile ('values')");
        List<String> unplaced = new ArrayList<>();
        byte[] bytes;
        try {
            bytes = SmartPdf.fill(pdf, values, unplaced);
        } catch (IOException | IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e.getClass().getSimpleName() + ": " + e.getMessage(), e);
        }
        String name = blankToNull(a.optString("file_name"));
        if (name == null) name = form + "_" + LocalDate.now() + ".pdf";
        if (!name.toLowerCase(Locale.ROOT).endsWith(".pdf")) name += ".pdf";
        Path out = uniqueFile(outputDir().resolve(name.replaceAll("[\\\\/:*?\"<>|]", "_")));
        Files.write(out, bytes);
        return "PDF inteligent completat: " + out + " (din " + pdf.getName() + ")\n"
                + (unplaced.isEmpty() ? "" : "Nu am gasit campuri pentru: " + String.join(", ", unplaced) + " (vedeti smart_pdf_fields)\n")
                + "Pasii persoanei: deschide PDF-ul in Adobe Reader (nu in alt cititor), verifica datele, apasa Validare; formularul ataseaza XML-ul si, daca o cere, arhiva ZIP; apoi il depune "
                + "(pentru " + form + " prin SPV). DUKIntegrator nu are validator pentru acest formular: regulile le aplica PDF-ul.";
    }

    /** JSON values as plain Java: arrays as lists, objects as maps, the rest as text. */
    private static Object plain(Object v) {
        if (v instanceof JsonObject o) {
            java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
            for (var e : o.entrySet()) if (e.getValue() != null) m.put(e.getKey(), plain(e.getValue()));
            return m;
        }
        if (v instanceof Iterable<?> it) {
            List<Object> l = new ArrayList<>();
            for (Object x : it) l.add(plain(x));
            return l;
        }
        if (v instanceof Number n) return new java.math.BigDecimal(n.toString()).stripTrailingZeros().toPlainString();
        return String.valueOf(v);
    }

    private static String efacturaCreate(JsonObject a) throws Exception {
        java.util.Map<String, String> sum = new java.util.LinkedHashMap<>();
        String xml = Filing.invoiceXml(a, sum);
        Invoices.Invoice check = Invoices.parse("nou", xml.getBytes(StandardCharsets.UTF_8));
        String name = blankToNull(a.optString("file_name"));
        if (name == null) name = "factura_" + need(a, "number").replaceAll("[^0-9A-Za-z_-]", "_") + ".xml";
        if (!name.toLowerCase(Locale.ROOT).endsWith(".xml")) name += ".xml";
        Path out = uniqueFile(outputDir().resolve(name.replaceAll("[\\\\/:*?\"<>|]", "_")));
        Files.writeString(out, xml);
        return "Factura " + check.number() + " din " + check.issueDate() + ": " + check.supplierName() + " -> " + check.customerName() + "\n"
                + "Fara TVA " + sum.get("net") + ", TVA " + sum.get("tax") + ", total " + sum.get("total") + " " + sum.get("currency") + "\n"
                + "XML salvat: " + out + "\n"
                + "Nu a fost trimisa. Regulile ANAF (CIUS-RO) nu sunt verificate local inca; anaf_test_upload o incarca in mediul de TEST, cu acordul persoanei.";
    }

    private static String etransportInfo(JsonObject a) {
        String part = a.optString("part").toLowerCase(Locale.ROOT);
        String file = switch (part) {
            case "notificare" -> "ttn_01_notificare_v2.xml";
            case "notificare_aic" -> "aic_01_notificare_v2.xml";
            case "corectie" -> "ttn_01_corectie_v2.xml";
            case "stergere" -> "stergere_1603.xml";
            case "confirmare" -> "aic_01_confirmare_v2.xml";
            case "modificare_vehicul" -> "aic_01_modifVehicul_v2.xml";
            default -> "schema_ETR_v2_20230126.xsd";
        };
        String text = Filing.resource(file);
        if (file.endsWith(".xml")) return "Exemplul ANAF " + file + (file.startsWith("stergere") ? " (vechi, namespace v1; schema curenta este v2)" : "") + ":\n" + text;
        return excerpt(file, text, blankToNull(a.optString("find")));
    }

    private static String etransportCheck(JsonObject a) throws IOException {
        String xml = need(a, "xml");
        String bad = Filing.etransportProblems(xml);
        if (bad != null) return "XML-ul NU respecta schema e-Transport v2:\n" + bad;
        String name = blankToNull(a.optString("file_name"));
        if (name == null) name = "etransport_" + LocalDate.now() + ".xml";
        if (!name.toLowerCase(Locale.ROOT).endsWith(".xml")) name += ".xml";
        Path out = uniqueFile(outputDir().resolve(name.replaceAll("[\\\\/:*?\"<>|]", "_")));
        Files.writeString(out, xml);
        return "XML-ul respecta schema e-Transport v2 (regulile Schematron ale ANAF nu sunt verificate local).\nSalvat: " + out
                + "\nNu a fost trimis. anaf_test_upload il incarca in mediul de TEST, cu acordul persoanei.";
    }

    /** A file the assistant names for upload: only from the output folder. */
    private static Path inOutput(String file) throws IOException {
        Path dir = outputDir().toRealPath();
        Path p = Path.of(file);
        if (!p.isAbsolute()) p = dir.resolve(file);
        p = p.toRealPath();
        if (!p.startsWith(dir)) throw new IllegalArgumentException("Se incarca doar fisiere din " + dir);
        return p;
    }

    private static String archiveSearch(JsonObject a) throws Exception {
        Archive.Store store = Archive.store();
        int page = 0;
        try {
            page = Math.max(0, (int) Double.parseDouble(a.optString("page")));
        } catch (NumberFormatException ignored) {
        }
        Archive.Page result = store.list(blankToNull(a.optString("source")), null, blankToNull(a.optString("cif")), blankToNull(a.optString("q")), page * 20, 20);
        StringBuilder b = new StringBuilder(result.total() + " documente in arhiva" + (result.total() > 20 ? " (pagina " + page + ", cate 20)" : "") + ":\n");
        for (Archive.Message m : result.items()) {
            Invoices.Invoice inv = m.source().equals("efactura") ? store.invoice(m.id()) : null;
            b.append("- ").append(m.createdAt()).append(" [").append(m.source()).append(' ').append(m.id()).append("] ").append(m.tip()).append(", CIF ").append(m.cif()).append(": ");
            if (inv != null) b.append("factura ").append(inv.number()).append(", ").append(inv.supplierName()).append(" -> ").append(inv.customerName()).append(", ").append(inv.total()).append(' ').append(inv.currency());
            else b.append(m.detalii());
            b.append('\n');
        }
        return b.toString();
    }

    private static String validateXml(JsonObject a) {
        FormsWebService.Prepared p = FormsWebService.prepare(blankToNull(a.optString("form")), null, need(a, "xml"), false, null, null);
        if (p.error != null) throw new IllegalArgumentException(String.valueOf(p.error.entity));
        try {
            return report(p);
        } finally {
            p.chosen.result.cleanup();
        }
    }

    private static String report(FormsWebService.Prepared p) {
        Result r = p.chosen.result;
        return p.chosen.version.form + " " + p.chosen.version.id + ": " + (r.resultCode == 0 ? "fara erori" : r.resultCode > 0 ? "cu atentionari" : "RESPINS")
                + " (cod " + r.resultCode + ")\n" + r.message.trim();
    }

    private static String createPdf(JsonObject a) throws IOException {
        List<String> files = strings(a.get("attachments"));
        return makePdf(need(a, "xml"), blankToNull(a.optString("form")), files, blankToNull(a.optString("file_name")), blankToNull(a.optString("session")));
    }

    // ---------------------------------------------------------------- form sessions

    private static String sessionOpen(JsonObject a) throws Exception {
        FormSessions.Session s = FormSessions.open(need(a, "form"), blankToNull(a.optString("name")), blankToNull(a.optString("cif")),
                blankToNull(a.optString("title")), blankToNull(a.optString("notes")));
        return "Sesiune deschisa: " + FormSessions.describe(s)
                + "\n\nPuneti in folderul cu documente hartiile din care se completeaza formularul (contract, dovezi de venit). Notati cu form_session_update ce lipseste. "
                + "Cand datele sunt complete, creati formularul cu create_pdf / create_c168 / create_d212_rent si parametrul session=" + s.id()
                + ". Persoana vede sesiunea in portalul local, pagina Mesaje SPV, si de acolo semneaza si trimite.";
    }

    private static String sessionUpdate(JsonObject a) throws Exception {
        FormSessions.Session s = FormSessions.update(FormSessions.need(need(a, "session")), blankToNull(a.optString("title")),
                a.has("notes") ? a.optString("notes") : null, blankToNull(a.optString("cif")), blankToNull(a.optString("xml")));
        return "Sesiune actualizata: " + FormSessions.describe(s);
    }

    private static String sessionList(JsonObject a) throws Exception {
        String status = blankToNull(a.optString("status"));
        StringBuilder b = new StringBuilder();
        for (FormSessions.Session s : FormSessions.list()) {
            if (status != null && !status.equalsIgnoreCase(s.status())) continue;
            b.append(FormSessions.describe(s)).append("\n\n");
        }
        return b.length() == 0 ? "Nicio sesiune" + (status == null ? "" : " cu starea " + status) + "." : b.toString().trim();
    }

    /** The first tax code the XML carries (cif, cui), for the session's record; null when it shows none. */
    private static String cifOf(String xml) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\b(?:cif|cui)\\w*=\"(?:RO)?(\\d{2,13})\"", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(xml);
        return m.find() ? m.group(1) : null;
    }

    /** Validates, makes the PDF with the files zipped as attachment, writes it to the output folder. */
    private static String makePdf(String xml, String form, List<String> attachments, String fileName, String session) throws IOException {
        FormSessions.Session open;
        try {
            open = session == null ? null : FormSessions.need(session);
        } catch (IllegalArgumentException | IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Sesiunea nu poate fi citita: " + e.getMessage(), e);
        }
        if (open != null && open.status().equals(FormSessions.SENT)) throw new IllegalArgumentException("Sesiunea " + open.name() + " a fost deja trimisa la ANAF; deschideti alta (o rectificativa)");
        File zip = null;
        boolean tempZip = false;
        try {
            if (!attachments.isEmpty()) {
                if (attachments.size() == 1 && attachments.get(0).toLowerCase(Locale.ROOT).endsWith(".zip")) {
                    zip = existing(attachments.get(0));
                } else {
                    zip = zipOf(attachments);
                    tempZip = true;
                }
            }
            FormsWebService.Prepared p = FormsWebService.prepare(form, null, xml, true, zip, null);
            if (p.error != null) {
                if (open != null) FormSessions.refused(open, xml, String.valueOf(p.error.entity));
                throw new IllegalArgumentException(String.valueOf(p.error.entity));
            }
            try {
                Result r = p.chosen.result;
                if (!r.hasPdf()) {
                    if (open != null) FormSessions.refused(open, xml, report(p));
                    throw new IllegalArgumentException("PDF-ul nu a fost creat.\n" + report(p) + "\n\nXML-ul folosit:\n" + xml);
                }
                // every form made is a session: one opened before (session=...), else one opened now under the file's name
                FormSessions.Session s;
                try {
                    s = open != null ? open : FormSessions.open(p.chosen.version.form, fileName, null, null, null);
                    s = FormSessions.built(s, r.pdf(), xml, report(p), cifOf(xml));
                } catch (IOException e) {
                    throw e;
                } catch (Exception e) {
                    throw new IOException("Formularul este valid, dar nu a putut fi salvat: " + e.getMessage(), e);
                }
                return "PDF creat: " + FormSessions.file(s, "pdf") + "\nXML: " + FormSessions.file(s, "xml") + "\n" + report(p)
                        + "\n\nSesiunea " + s.name() + " [" + s.id() + "] este acum validata: persoana o vede in portalul local, pagina Mesaje SPV, de unde o poate semna si trimite. "
                        + "Poate si incarca PDF-ul asa cum este in SPV (Spatiul Privat Virtual), la depunerea declaratiilor, fara semnatura electronica.";
            } finally {
                p.chosen.result.cleanup();
            }
        } finally {
            if (tempZip && zip != null) FormsWebService.deleteTemp(zip);
        }
    }

    // ---------------------------------------------------------------- C168

    /** A declaration built from answers: its XML, the PDF's name, what to check, and how the sums were worked out. */
    record Built(String xml, String fileName, List<String> warnings, String notes) {
    }

    private static String createC168(JsonObject a) throws IOException {
        List<String> files = strings(a.get("contract_files"));
        if (files.isEmpty()) throw new IllegalArgumentException("Lipseste contractul scanat ('contract_files'): ANAF cere contractul atasat la C168");
        Built b = c168(a);
        String done = makePdf(b.xml(), "C168", files, b.fileName(), blankToNull(a.optString("session")));
        return b.warnings().isEmpty() ? done : done + "\n\nDe verificat:\n- " + String.join("\n- ", b.warnings());
    }

    /** C168 from answers (the same fields as the create_c168 tool, without the files). */
    static Built c168(JsonObject a) {
        JsonObject landlord = object(a, "landlord");
        JsonObject contract = object(a, "contract");
        List<JsonObject> tenants = objects(a.get("tenants"), "tenants");

        String last = up(need(landlord, "last_name")), first = up(need(landlord, "first_name"));
        String cnp = cnp(need(landlord, "cnp"));
        JsonObject la = object(landlord, "address");
        LocalDate signed = date(need(contract, "date"), "contract.date");
        String year = a.optString("year").isBlank() || a.optString("year").equals("null") ? String.valueOf(signed.getYear()) : integer(a.optString("year"), "year");
        List<String> warnings = new ArrayList<>();

        StringBuilder x = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        x.append("<c168 xmlns=\"mfp:anaf:dgti:c168:declaratie:v3\"").append(attr("an", year)).append(attr("luna", "12"))
                .append(attr("nume_decl", last)).append(attr("pren_decl", first)).append(attr("func_decl", "PROPRIETAR"))
                .append(attr("d_rec", "true".equalsIgnoreCase(a.optString("correction")) ? "1" : "0")).append(attr("den_L", last + " " + first)).append(attr("cif", cnp))
                .append(attr("tip_locator", "1")).append(attr("RS_L", "1"))
                .append(addressAttrs(la, "_L", true, warnings, "proprietar"))
                .append(attrOpt("tel_L", digits(landlord.optString("phone")))).append(attrOpt("email_L", landlord.optString("email")))
                .append(">\n");
        JsonObject pa = object(contract, "property_address");
        JsonObject amendment = a.get("amendment") instanceof JsonObject am ? am : null;
        JsonObject termination = a.get("termination") instanceof JsonObject te ? te : null;
        if (amendment != null && termination != null) throw new IllegalArgumentException("Un C168 este fie pentru un act aditional, fie pentru incetare, nu pentru amandoua");
        String currency = contract.optString("currency").isBlank() || contract.optString("currency").equals("null") ? "RON" : up(contract.optString("currency"));
        StringBuilder change = new StringBuilder();
        if (amendment != null) {
            String end = amendment.optString("end");
            String cur = amendment.optString("currency");
            change.append(attr("nr_M", need(amendment, "number"))).append(attr("data_M", RO_DATE.format(date(need(amendment, "date"), "amendment.date"))))
                    .append(attr("per1_M", RO_DATE.format(date(need(amendment, "start"), "amendment.start"))))
                    .append(attrOpt("per2_M", end.isBlank() || end.equals("null") ? "" : RO_DATE.format(date(end, "amendment.end"))))
                    .append(attr("chirie2", integer(need(amendment, "monthly_rent"), "amendment.monthly_rent")))
                    .append(attr("moneda2", cur.isBlank() || cur.equals("null") ? currency : up(cur)));
        }
        if (termination != null) {
            change.append(attr("nr_S", need(termination, "number"))).append(attr("data_S", RO_DATE.format(date(need(termination, "date"), "termination.date"))))
                    .append(attr("per1_S", RO_DATE.format(date(need(termination, "start"), "termination.start"))))
                    .append(attrOpt("motiv_S", termination.optString("reason").equals("null") ? "" : up(termination.optString("reason"))));
        }
        x.append("  <contract").append(attr("ID_contract", "1")).append(attr("bifa_modif", amendment != null ? "1" : "0"))
                .append(attr("bifa_incet", termination != null ? "1" : "0"))
                .append(attr("nr_I", need(contract, "number"))).append(attr("data_I", RO_DATE.format(signed)))
                .append(attr("per1_C", RO_DATE.format(date(need(contract, "start"), "contract.start"))))
                .append(attrOpt("per2_C", contract.optString("end").isBlank() || contract.optString("end").equals("null") ? "" : RO_DATE.format(date(contract.optString("end"), "contract.end"))))
                .append(attr("bifa_bun", "1"))
                .append(addressAttrs(pa, "_C", false, warnings, "locuinta"))
                .append(attr("chirie1", integer(need(contract, "monthly_rent"), "monthly_rent")))
                .append(attr("moneda1", currency))
                .append(change)
                .append(">\n");
        int i = 1;
        for (JsonObject t : tenants) {
            String tc = t.optString("cnp_or_cif").replaceAll("\\s", "");
            x.append("    <locatar").append(attr("ID_locatar", String.valueOf(i++))).append(attr("den_Ch", up(need(t, "name"))))
                    .append(attrOpt("cif_Ch", tc.equals("null") ? "" : tc)).append(attr("RS_Ch", "1"))
                    .append(addressAttrs(object(t, "address"), "_Ch", false, warnings, "chirias"))
                    .append("/>\n");
        }
        x.append("    <locator").append(attr("ID_locator", "1")).append(attr("d_decl", "1")).append(attr("den_P", last + " " + first))
                .append(attr("cif_P", cnp)).append(attr("calit_locator_P", "1")).append(attr("tip_locator_P", "1")).append(attr("RS_P", "1"))
                .append(addressAttrs(la, "_P", true, warnings, "proprietar"))
                .append("/>\n");
        x.append("  </contract>\n</c168>\n");
        return new Built(x.toString(), "C168_" + last + "_" + RO_DATE.format(signed).replace('.', '-') + ".pdf", warnings, "");
    }

    /** judet, localit, strada, nr (+ codes, details, postal code) with the suffix of the section. */
    private static String addressAttrs(JsonObject ad, String sfx, boolean codesRequired, List<String> warnings, String who) {
        StringBuilder b = new StringBuilder();
        String county = integer(need(ad, "county_code"), "county_code");
        String locality = up(need(ad, "locality"));
        // ANAF's county list has Bucharest once, as 40 (webnom.anaf.ro/Nomenclatoare/api/judete): the sectors' 41-46
        // pass the validator but ANAF refuses them after filing (I007). The sector stays in the locality.
        if (county.matches("4[1-6]")) {
            String sector = "SECTOR " + (Integer.parseInt(county) - 40);
            if (!locality.contains(sector)) locality = locality.replaceAll("\\s*SECTOR(UL)?\\s*\\d\\s*", " ").trim() + " " + sector;
            county = "40";
        }
        b.append(attr("judet" + sfx, county));
        String lc = ad.optString("locality_code"), sc = ad.optString("street_code");
        boolean noLc = lc.isBlank() || lc.equals("null"), noSc = sc.isBlank() || sc.equals("null");
        lc = noLc ? "" : integer(lc, "locality_code");
        sc = noSc ? "" : integer(sc, "street_code");
        String street = up(need(ad, "street"));
        // where the codes are required (the landlord), the missing ones come from ANAF's nomenclature: ANAF checks them
        // only after filing, so a 0 that the validator lets through can still be refused. Where they are optional
        // (the property, the tenants) they stay out: nothing to be refused.
        if (codesRequired && (noLc || noSc)) {
            List<String> found = new ArrayList<>(), missing = new ArrayList<>();
            if (noLc) {
                Nomenclatoare.Entry l = Nomenclatoare.locality(county, locality);
                if (l != null) {
                    lc = l.code();
                    found.add("localitate " + l.code() + " (" + l.name() + ")");
                } else missing.add("localitatea „" + locality + "”");
            }
            if (noSc && !lc.isEmpty()) {
                Nomenclatoare.Entry s = Nomenclatoare.street(county, lc, street);
                if (s != null) {
                    sc = s.code();
                    found.add("strada " + s.code() + " (" + s.name() + ")");
                } else missing.add("strada „" + street + "”");
            } else if (noSc) missing.add("strada „" + street + "”");
            if (warnings.stream().noneMatch(w -> w.contains(" " + who + ":"))) {
                if (!found.isEmpty()) warnings.add("codurile din nomenclatorul ANAF pentru " + who + ": " + String.join(", ", found) + "; verificati ca sunt localitatea si strada corecte");
                if (!missing.isEmpty()) warnings.add("nu am gasit in nomenclatorul ANAF (webnom.anaf.ro) codul pentru " + who + ": " + String.join(", ", missing)
                        + "; a ramas 0, pe care ANAF il poate respinge dupa depunere. Dati locality_code/street_code sau verificati numele.");
            }
        }
        if (codesRequired || !lc.isEmpty()) b.append(attr("cod_localit" + sfx, lc.isEmpty() ? "0" : lc));
        if (codesRequired || !sc.isEmpty()) b.append(attr("cod_strada" + sfx, sc.isEmpty() ? "0" : sc));
        b.append(attr("localit" + sfx, locality)).append(attr("strada" + sfx, street))
                .append(attr("nr" + sfx, up(need(ad, "number"))));
        String details = ad.optString("details");
        if (!details.isBlank() && !details.equals("null")) b.append(attr("adresa" + sfx, up(details)));
        String pc = ad.optString("postal_code");
        if (!pc.isBlank() && !pc.equals("null")) b.append(attr("codp" + sfx, pc.trim()));
        return b.toString();
    }

    // ---------------------------------------------------------------- D212, rent

    /** Gross minimum wage per year, for the CASS threshold of 6 minimum wages (Codul fiscal art. 170). */
    private static long minimumWage(int year) {
        return switch (year) {
            case 2023 -> 3000;
            case 2024 -> 3300;
            case 2025 -> 4050;
            default -> 4050;   // assumed the same as 2025 until a newer one is added here
        };
    }

    private static String createD212Rent(JsonObject a) throws IOException {
        Built b = d212Rent(a);
        return makePdf(b.xml(), "D212", List.of(), b.fileName(), blankToNull(a.optString("session"))) + b.notes();
    }

    /** D212 for rent from answers (the same fields as the create_d212_rent tool). */
    static Built d212Rent(JsonObject a) {
        int year = Integer.parseInt(integer(need(a, "year"), "year"));
        if (year < 2025) throw new IllegalArgumentException("Unealta acopera veniturile din 2025 incolo (formularul curent); pentru ani anteriori folositi create_pdf cu XML-ul complet");
        String last = up(need(a, "last_name")), first = up(need(a, "first_name"));
        String cnp = cnp(need(a, "cnp"));
        List<JsonObject> rentals = objects(a.get("rentals"), "rentals");
        StringBuilder caps = new StringBuilder();
        long totalTax = 0, totalNet = 0;
        StringBuilder calc = new StringBuilder();
        for (JsonObject r : rentals) {
            long gross;
            String g = r.optString("gross_income");
            if (!g.isBlank() && !g.equals("null")) gross = Long.parseLong(integer(g, "gross_income"));
            else gross = Long.parseLong(integer(need(r, "monthly_rent"), "monthly_rent")) * Long.parseLong(integer(need(r, "months"), "months"));
            long expenses = Math.round(gross * 0.20);
            long net = gross - expenses;
            long tax = Math.round(net * 0.10);
            totalNet += net;
            totalTax += tax;
            String start = r.optString("start"), end = r.optString("end");
            String s = start.isBlank() || start.equals("null") ? "01.01." + year : RO_DATE.format(date(start, "start"));
            String e = end.isBlank() || end.equals("null") ? "31.12." + year : RO_DATE.format(date(end, "end"));
            caps.append("  <cap11").append(attr("scutire", "0")).append(attr("reg", "0")).append(attr("categ_venit", "1015"))
                    .append(attr("det_ven_net", "1")).append(attr("descriere_sediu_bun", up(need(r, "property_address"))))
                    .append(attr("data_incep", s)).append(attr("data_sf", e))
                    .append(attr("venit_brut", String.valueOf(gross))).append(attr("chelt_deduc", String.valueOf(expenses)))
                    .append(attr("venit_net_anual", String.valueOf(net))).append(attr("impozit11", String.valueOf(tax))).append("/>\n");
            calc.append(String.format("- %s: venit brut %,d lei, cheltuieli forfetare 20%% %,d, venit net %,d, impozit 10%% %,d lei%n",
                    r.optString("property_address"), gross, expenses, net, tax));
        }
        long threshold = 6 * minimumWage(year);
        if (totalNet >= threshold) {
            throw new IllegalArgumentException(String.format("Venitul net din chirii (%,d lei) atinge pragul de 6 salarii minime (%,d lei) pentru %d: se datoreaza si CASS, "
                    + "pe care aceasta unealta nu il completeaza. Pentru declaratia completa folositi PDF-ul inteligent ANAF (sau, cu un asistent AI, create_pdf).", totalNet, threshold, year));
        }
        int digitSum = 0;
        for (char c : cnp.toCharArray()) digitSum += c - '0';
        StringBuilder x = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        x.append("<d212 xmlns=\"mfp:anaf:dgti:d212:declaratie:v11\"").append(attr("d_rec", "0")).append(attr("rectif1", "0")).append(attr("rectif2", "0"))
                .append(attr("totalPlata_A", String.valueOf(digitSum)))   // ANAF's control rule R4: the sum of the CNP's digits
                .append(attr("luna_r", "12")).append(attr("an_r", String.valueOf(year))).append(attr("bifa_succesor", "0"))
                .append(attr("anulare_litA", "0")).append(attr("anulare_litB", "0")).append(attr("bifa_conformare", "0"))
                .append(attr("bifa111", "1")).append(attr("bifa112", "0")).append(attr("bifa113", "0")).append(attr("bifa121", "0"))
                .append(attr("bifa122", "0")).append(attr("bifa131", "0")).append(attr("bifa132", "0")).append(attr("bifa14", "0"))
                .append(attr("bifa15", "0")).append(attr("bifa18", "0"))
                .append(attr("nume_c", last + " " + first)).append(attr("adresa_c", up(need(a, "address"))))
                .append(attrOpt("telefon_c", digits(a.optString("phone")))).append(attrOpt("email_c", a.optString("email")))
                .append(attr("cif", cnp)).append(attr("nerezident", "0")).append(">\n");
        x.append("  <oblig_realizat").append(attr("oblimpoz_real_total", String.valueOf(totalTax))).append(attr("oblimpoz_real_anticipat", "0"))
                .append(attr("oblimpoz_real_dif_deplata", String.valueOf(totalTax))).append(attr("oblimpoz_real_dif_restituit", "0"))
                .append(attr("impozit_venit_plus", String.valueOf(totalTax))).append(attr("impozit_venit_minus", "0"))
                .append(attr("dif_de_plata", String.valueOf(totalTax))).append(attr("dif_de_restituit", "0")).append("/>\n");
        x.append(caps).append("</d212>\n");
        return new Built(x.toString(), "D212_" + year + "_" + last + ".pdf", List.of(), String.format("%n%nCalcul:%n%sImpozit de plata: %,d lei. Venitul net total (%,d lei) este sub pragul CASS de 6 salarii minime (%,d lei).%n"
                + "Termen: 25 mai %d. Verificati sumele inainte de depunere; acesta nu este un sfat fiscal.", calc, totalTax, totalNet, threshold, year + 1));
    }

    // ---------------------------------------------------------------- helpers

    private static JsonObject object(JsonObject a, String key) {
        if (a.get(key) instanceof JsonObject o) return o;
        throw new IllegalArgumentException("Lipseste '" + key + "' (obiect)");
    }

    private static List<JsonObject> objects(Object v, String key) {
        List<JsonObject> out = new ArrayList<>();
        if (v instanceof JsonArray arr) for (Object o : arr) if (o instanceof JsonObject j) out.add(j);
        if (v instanceof JsonObject j) out.add(j);
        if (out.isEmpty()) throw new IllegalArgumentException("Lipseste '" + key + "' (lista)");
        return out;
    }

    private static List<String> strings(Object v) {
        List<String> out = new ArrayList<>();
        if (v instanceof JsonArray arr) for (Object o : arr) if (o != null && !o.toString().isBlank()) out.add(o.toString());
        if (v instanceof String s && !s.isBlank()) out.add(s);
        return out;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() || s.equals("null") ? null : s.trim();
    }

    private static String up(String s) {
        return s.trim().toUpperCase(new Locale("ro"));
    }

    private static String digits(String s) {
        return s == null || s.equals("null") ? "" : s.replaceAll("\\D", "");
    }

    private static String integer(String s, String field) {
        try {
            return new BigDecimal(s.trim().replace(",", ".")).setScale(0, java.math.RoundingMode.HALF_UP).toPlainString();
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("'" + field + "' trebuie sa fie un numar: " + s);
        }
    }

    private static LocalDate date(String s, String field) {
        String t = s.trim();
        for (String pattern : new String[]{"dd.MM.yyyy", "d.M.yyyy", "yyyy-MM-dd", "dd/MM/yyyy"}) {
            try {
                return LocalDate.parse(t, DateTimeFormatter.ofPattern(pattern));
            } catch (Exception ignored) {
                // next
            }
        }
        throw new IllegalArgumentException("'" + field + "' nu este o data (zz.ll.aaaa): " + s);
    }

    /** A CNP with a correct control digit. */
    private static String cnp(String s) {
        String c = s.replaceAll("\\s", "");
        if (!c.matches("\\d{13}")) throw new IllegalArgumentException("CNP-ul are 13 cifre: " + s);
        String k = "279146358279";
        int sum = 0;
        for (int i = 0; i < 12; i++) sum += (c.charAt(i) - '0') * (k.charAt(i) - '0');
        int control = sum % 11 == 10 ? 1 : sum % 11;
        if (control != c.charAt(12) - '0') throw new IllegalArgumentException("CNP-ul " + c + " nu este valid (cifra de control)");
        return c;
    }

    private static String attr(String name, String value) {
        return " " + name + "=\"" + esc(value) + "\"";
    }

    private static String attrOpt(String name, String value) {
        return value == null || value.isBlank() || value.equals("null") ? "" : attr(name, value.trim());
    }

    private static String esc(String v) {
        return v.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static File existing(String path) {
        File f = new File(path.replaceFirst("^~", System.getProperty("user.home")));
        if (!f.isFile()) throw new IllegalArgumentException("Nu gasesc fisierul: " + path);
        return f;
    }

    private static File zipOf(List<String> paths) throws IOException {
        Path dir = Files.createTempDirectory(Result.workDir(), "anaf");
        File zip = dir.resolve("contract.zip").toFile();
        try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(zip.toPath()))) {
            for (String p : paths) {
                File f = existing(p);
                z.putNextEntry(new ZipEntry(f.getName()));
                Files.copy(f.toPath(), z);
                z.closeEntry();
            }
        }
        return zip;
    }

    /**
     * Where the documents the assistant creates go (Folders): ANAF_OUTPUT, the person's choice (an older version's
     * easyforme.ro in Documents stays where it is), else "documente" in the user's easyforme.ro folder.
     */
    static Path outputDir() throws IOException {
        Path dir = Folders.path(Folders.Kind.DOCUMENTS);
        Files.createDirectories(dir);
        return dir;
    }

    private static volatile Path documents;

    /**
     * The Documents folder as Windows knows it ("Personal" under User Shell Folders): moved to OneDrive or another
     * drive, it is no longer ~/Documents, and a folder there would not be the one Explorer shows. Elsewhere, and when
     * Windows does not say, ~/Documents.
     */
    static Path documentsDir() {
        Path d = documents;
        if (d != null) return d;
        d = Path.of(System.getProperty("user.home"), "Documents");
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
            try {
                Process p = new ProcessBuilder("reg", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\User Shell Folders", "/v", "Personal")
                        .redirectErrorStream(true).start();
                String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.Charset.defaultCharset());
                if (p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() == 0) {
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("Personal\\s+REG_(?:EXPAND_)?SZ\\s+(.+)").matcher(out);
                    if (m.find()) {
                        String v = expandEnv(m.group(1).trim());
                        Path found = Path.of(v);
                        if (found.isAbsolute() && Files.isDirectory(found)) d = found;
                    }
                }
            } catch (Exception e) {
                // no reg.exe, or no answer: ~/Documents
            }
        }
        documents = d;
        return d;
    }

    /** %USERPROFILE% and the like, as Windows writes them in the registry. */
    static String expandEnv(String s) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("%([^%]+)%").matcher(s);
        StringBuilder b = new StringBuilder();
        while (m.find()) {
            String v = System.getenv(m.group(1));
            m.appendReplacement(b, java.util.regex.Matcher.quoteReplacement(v != null ? v : m.group()));
        }
        m.appendTail(b);
        return b.toString();
    }

    private static Path uniqueFile(Path p) {
        if (!Files.exists(p)) return p;
        String n = p.getFileName().toString();
        String base = n.replaceAll("(?i)\\.pdf$", "");
        for (int i = 2; ; i++) {
            Path q = p.resolveSibling(base + "_" + i + ".pdf");
            if (!Files.exists(q)) return q;
        }
    }
}
