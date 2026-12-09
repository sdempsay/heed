package org.dempsay.heed;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Tests for {@link ApiKeys}.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public class ApiKeysTest {

    @Test
    public void acceptsSharedKeyAndRejectsOthers() {
        final ApiKeys keys = new ApiKeys("shared-key");

        assertTrue(keys.isValid("shared-key"));
        assertFalse(keys.isValid("other-key"));
        assertFalse(keys.isValid(null));
    }

    @Test
    public void agentKeysAreValidAndIndividuallyRevocable() {
        final ApiKeys keys = new ApiKeys("shared-key");
        keys.issueAgentKey("agent-1", "agent-key-1");
        keys.issueAgentKey("agent-2", "agent-key-2");
        assertTrue(keys.isValid("agent-key-1"));
        assertTrue(keys.isValid("agent-key-2"));

        assertTrue(keys.revokeAgentKey("agent-1"));
        assertFalse(keys.isValid("agent-key-1"));

        // Revoking one agent key leaves the other agent and the shared key intact.
        assertTrue(keys.isValid("agent-key-2"));
        assertTrue(keys.isValid("shared-key"));
        assertFalse(keys.revokeAgentKey("agent-1"));
    }

    @Test
    public void rejectsKeysThatOnlyNearlyMatch() {
        final ApiKeys keys = new ApiKeys("shared-key");
        keys.issueAgentKey("agent-1", "agent-key-1");

        // Comparison is whole-key: prefixes, suffixes, and one-character
        // variants of a valid key are rejected, not partially matched.
        assertFalse(keys.isValid("shared"));
        assertFalse(keys.isValid("shared-key-extra"));
        assertFalse(keys.isValid("agent"));
        assertFalse(keys.isValid("agent-key-1-extra"));
    }
}
