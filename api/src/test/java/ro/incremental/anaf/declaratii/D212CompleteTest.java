package ro.incremental.anaf.declaratii;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The complete D212 form: the XML built from the form's values passes ANAF's validator. */
class D212CompleteTest {

    @BeforeAll
    static void requireAgplValidator() {
        Assumptions.assumeTrue(ValidatorBackend.available(), "AGPL validator engine not included in commercial edition");
    }

    private static int validate(String json) throws Exception {
        String xml = WebForms.d212Xml((JsonObject) JsonParser.parse(json));
        FormsWebService.Prepared p = FormsWebService.prepare("D212", null, xml, false, null, null);
        try {
            assertNull(p.error);
            return p.chosen.result.resultCode == 0 ? 0 : fail(p.chosen.result.message + "\n" + xml);
        } finally {
            p.chosen.result.cleanup();
        }
    }

    @Test
    void rentAboveTheCassThreshold() throws Exception {
        assertEquals(0, validate("""
                {"d212":{"an_r":"2025","nume_c":"POPESCU ION","adresa_c":"BUCURESTI","cif":"1800101410013","bifa111":"1","bifa132":"1"},
                 "oblig_realizat":{"bifa_cass_real":"1","cass_ven_cfb":"28800","cass_total_ven":"28800","cass_baza":"24300","cass_datorat":"2430","cass_dif_plus":"2430",
                   "oblimpoz_real_total":"2880","oblimpoz_real_anticipat":"0","oblimpoz_real_dif_deplata":"2880","oblimpoz_real_dif_restituit":"0",
                   "impozit_venit_plus":"2880","impozit_venit_minus":"0","cass_plus":"2430","dif_de_plata":"5310","dif_de_restituit":"0"},
                 "cap11":[{"categ_venit":"1015","det_ven_net":"1","descriere_sediu_bun":"BUCURESTI","data_incep":"2025-01-01","data_sf":"2025-12-31",
                   "venit_brut":"36000","chelt_deduc":"7200","venit_net_anual":"28800","venit_recalculat":"28800","impozit11":"2880"}]}"""));
    }

    @Test
    void cassOptionWithASpouse() throws Exception {
        assertEquals(0, validate("""
                {"d212":{"an_r":"2025","nume_c":"POPESCU ION","adresa_c":"BUCURESTI","cif":"1800101410013"},
                 "oblig_estimat":{"bifa_optiune":"1","situatie_optiune":"E","baza_optiune":"24300","cass_optiune":"2430","bifa_optiune_coasigurat":"1",
                   "totalCassDatoratCoasigurat":"2430","totalCassDatorat":"4860"},
                 "coasigurat":[{"tipCoasigurat":"1","numeCoasigurat":"IONESCU MARIA","cnpCoasigurat":"2850202420028","bazaCassCoasigurat":"24300","cassDatoratCoasigurat":"2430"}]}"""));
    }
}
