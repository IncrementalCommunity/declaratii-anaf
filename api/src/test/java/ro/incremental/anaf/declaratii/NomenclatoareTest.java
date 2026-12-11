package ro.incremental.anaf.declaratii;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Names as people write them, matched to ANAF's nomenclature as webnom.anaf.ro writes it (offline: sample lists). */
class NomenclatoareTest {

    private static final List<Nomenclatoare.Entry> ILFOV = Nomenclatoare.parse("""
            [{"denumire":"Bragadiru Orş. ","cod":"12","siruta":"179221"},
             {"denumire":"Voluntari Orş.","cod":"132","siruta":"179551"},
             {"denumire":"Voluntari Sat  - Orş. Voluntari","cod":"131","siruta":"179560"},
             {"denumire":"Corbeanca","cod":"40","siruta":"100834"},
             {"denumire":"Corbeanca Sat - Com. Corbeanca","cod":"41","siruta":"100843"}]""");

    private static final List<Nomenclatoare.Entry> BUCURESTI = Nomenclatoare.parse("""
            [{"denumire":"1 Sector  - Mun. Bucureşti","cod":"1"},{"denumire":"2 Sector  - Mun. Bucureşti","cod":"2"},
             {"denumire":"6 Sector  - Mun. Bucureşti","cod":"6"}]""");

    private static final List<Nomenclatoare.Entry> STRAZI = Nomenclatoare.parse("""
            [{"denumire":"Str. Constelaţiei","cod":"324"},{"denumire":"Bld. Lacul Tei","cod":"551"},
             {"denumire":"Str. Lacul Tei","cod":"552"},{"denumire":"Aleea Ardealului","cod":"16"},
             {"denumire":"Şos. Afumaţi","cod":"9"}]""");

    @Test
    void theTownWinsOverTheVillageOfTheSameName() {
        assertEquals("132", Nomenclatoare.matchLocality(ILFOV, "Voluntari").code());
        assertEquals("132", Nomenclatoare.matchLocality(ILFOV, "VOLUNTARI").code());
        assertEquals("132", Nomenclatoare.matchLocality(ILFOV, "Oras Voluntari").code());
        assertEquals("40", Nomenclatoare.matchLocality(ILFOV, "Corbeanca").code());
        assertEquals("12", Nomenclatoare.matchLocality(ILFOV, "Bragadiru").code());
        assertNull(Nomenclatoare.matchLocality(ILFOV, "Otopeni"), "not in the list: no code rather than a wrong one");
    }

    @Test
    void bucharestsSectorIsTheLocality() {
        assertEquals("2", Nomenclatoare.matchLocality(BUCURESTI, "BUCURESTI SECTOR 2").code());
        assertEquals("6", Nomenclatoare.matchLocality(BUCURESTI, "Bucureşti, sectorul 6").code());
        assertNull(Nomenclatoare.matchLocality(BUCURESTI, "Bucuresti Sector 4"));
    }

    @Test
    void streetsWithOrWithoutTheirKind() {
        assertEquals("324", Nomenclatoare.matchStreet(STRAZI, "Constelatiei").code());
        assertEquals("324", Nomenclatoare.matchStreet(STRAZI, "STR. CONSTELAȚIEI").code(), "ș with comma as ş with cedilla");
        assertEquals("324", Nomenclatoare.matchStreet(STRAZI, "Strada Constelatiei").code());
        assertEquals("551", Nomenclatoare.matchStreet(STRAZI, "Bulevardul Lacul Tei").code());
        assertEquals("551", Nomenclatoare.matchStreet(STRAZI, "B-dul Lacul Tei").code());
        assertEquals("552", Nomenclatoare.matchStreet(STRAZI, "Strada Lacul Tei").code());
        assertNull(Nomenclatoare.matchStreet(STRAZI, "Lacul Tei"), "two kinds share the name and none was written");
        assertEquals("9", Nomenclatoare.matchStreet(STRAZI, "Soseaua Afumati").code());
        assertEquals("16", Nomenclatoare.matchStreet(STRAZI, "Al. Ardealului").code());
        assertNull(Nomenclatoare.matchStreet(STRAZI, "Str. Inexistenta"));
    }
}
