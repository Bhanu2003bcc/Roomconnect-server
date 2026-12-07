package com.roomconnect.modules.salesforce;

import com.roomconnect.shared.config.SalesforceProperties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SalesforcePropertiesTest {

    @Test
    void validate_whenDisabled_succeedsWithoutCredentials() {
        SalesforceProperties props = new SalesforceProperties();
        assertFalse(props.isEnabled());
        assertDoesNotThrow(props::validate);
    }

    @Test
    void validate_whenEnabledWithValidConfig_succeeds() {
        SalesforceProperties props = validEnabledProperties();
        assertDoesNotThrow(props::validate);
    }

    @Test
    void validate_whenEnabledWithMissingClientId_throws() {
        SalesforceProperties props = validEnabledProperties();
        props.setClientId("   ");
        assertThrows(IllegalStateException.class, props::validate);
    }

    @Test
    void validate_whenEnabledWithMissingClientSecret_throws() {
        SalesforceProperties props = validEnabledProperties();
        props.setClientSecret(null);
        assertThrows(IllegalStateException.class, props::validate);
    }

    @Test
    void validate_whenEnabledWithInvalidApiVersion_throws() {
        SalesforceProperties props = validEnabledProperties();
        props.setApiVersion("62.0");
        assertThrows(IllegalStateException.class, props::validate);
    }

    private SalesforceProperties validEnabledProperties() {
        SalesforceProperties props = new SalesforceProperties();
        props.setEnabled(true);
        props.setLoginUrl("https://login.salesforce.com");
        props.setClientId("test-client-id");
        props.setClientSecret("test-client-secret");
        props.setApiVersion("v62.0");
        props.setExternalIdField("RoomConnect_User_ID__c");
        props.setLeadSource("Web");
        props.setLeadStatus("New");
        return props;
    }
}
