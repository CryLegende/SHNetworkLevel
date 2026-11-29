package org.Cry_Legende.sHNetworkLevel;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ExpActionBarTest {

    @Test
    void nombresAvecUneEspaceEntreLesMilliers() {
        assertEquals("0", ExpActionBar.number(0));
        assertEquals("340", ExpActionBar.number(340));
        assertEquals("1 234", ExpActionBar.number(1234));
        assertEquals("1 234 567", ExpActionBar.number(1234567));
    }
}
