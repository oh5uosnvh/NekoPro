package io.nekohasekai.sagernet.ipinfo

import org.junit.Assert.*
import org.junit.Test

class QueryPresentationTest {
    @Test fun onlyManualMainlandResultsOmitTheFourFacts() {
        val mainland = AddressReport.parse("""{"ip":"1.1.1.1","location":{"country":"CN"},"native":{"regCountry":"US"}}""", null)!!
        assertFalse(mainland.showExtraFacts(true)); assertTrue(mainland.showExtraFacts(false))
        for (cc in listOf("US", "HK", "", "TW")) assertTrue(mainland.copy(country = cc, registered = "CN").showExtraFacts(true))
    }
}
