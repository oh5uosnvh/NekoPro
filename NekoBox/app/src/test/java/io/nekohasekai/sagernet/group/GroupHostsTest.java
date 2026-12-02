package io.nekohasekai.sagernet.group;

import java.util.Arrays;
import java.util.Map;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class GroupHostsTest {
    @Test public void editorPreviewUsesOnlyDomainsInTheDraftAndKeepsAliasTargets() {
        String draft = "proxies: [{server: new.example}, {server: 192.0.2.8}]\n" +
                "hosts: {new.example: alias.example, alias.example: 192.0.2.2, old.example: 192.0.2.3}\n";
        assertEquals(2, GroupHosts.fromDraft(draft).size());
        assertTrue(GroupHosts.fromDraft(draft).containsKey("new.example"));
        assertTrue(GroupHosts.fromDraft(draft).containsKey("alias.example"));
        assertTrue(GroupHosts.fromDraft(draft + "dns: {use-hosts: false}\n").isEmpty());
    }
    @Test public void supportsPre26YamlAliasesWildcardsAndMultiAddress() {
        Map<String,List<String>> h = GroupHosts.parseHosts("*.example: 192.0.2.1\n+.example: [192.0.2.2, '2001:db8::1']\nNode.Example.: alias.test\nalias.test: 192.0.2.3\n");
        assertEquals("node.example", GroupHosts.bestMatch(h, "NODE.example."));
        assertEquals("*.example", GroupHosts.bestMatch(h, "other.example"));
        assertEquals("+.example", GroupHosts.bestMatch(h, "two.level.example"));
        assertEquals(Arrays.asList("192.0.2.2", "2001:db8::1"), h.get("+.example"));
        assertEquals(h, GroupHosts.parseHosts(GroupHosts.dump(h)));
    }
    @Test public void rejectsMalformedUnsafeAndCyclicInput() {
        for (String text : Arrays.asList("a.test: [192.0.2.1, b.test]", "a.test: []", "a.test: b.test\nb.test: a.test", "a.test: 192.0.2.1\nA.TEST.: 192.0.2.2", "a.test: !!java.lang.ProcessBuilder {}", "a.test: http://bad.test", "a.test: [1, 2]", "a.test: [300.1.1.1, 192.0.2.1]")) {
            assertThrows(text, IllegalArgumentException.class, () -> GroupHosts.parseHosts(text));
        }
    }
    @Test public void acceptsEmptyDeletionAndHonorsSubscriptionUseHostsFalse() {
        assertTrue(GroupHosts.parseHosts("").isEmpty());
        assertTrue(GroupHosts.parseHosts("{}").isEmpty());
        assertTrue(GroupHosts.fromSubscription("hosts:\n  a.test: 192.0.2.1\ndns:\n  use-hosts: false").isEmpty());
        assertEquals(Arrays.asList("192.0.2.1"), GroupHosts.fromSubscription("hosts:\n  a.test: 192.0.2.1").get("a.test"));
    }
    @Test public void oneLevelWildcardDoesNotMatchApexOrDeepNames() {
        assertTrue(GroupHosts.matches("*.example", "one.example"));
        assertFalse(GroupHosts.matches("*.example", "example"));
        assertFalse(GroupHosts.matches("*.example", "two.one.example"));
        assertFalse(GroupHosts.matches(".example", "example"));
        assertTrue(GroupHosts.matches("+.example", "example"));
    }
    @Test public void importedYamlKeepsMatchedHostsAndAliasDependenciesOnly() {
        String yaml = "dns:\n  use-hosts: true\nhosts:\n"
            + "  first.example: target.example\n  target.example: 192.0.2.10\n"
            + "  other.example: 192.0.2.11\nproxies:\n  - server: first.example\n";
        Map<String, List<String>> imported = GroupHosts.fromImportedFile(yaml, Arrays.asList("FIRST.example", "bad value"));
        assertEquals(Arrays.asList("target.example"), imported.get("first.example"));
        assertEquals(Arrays.asList("192.0.2.10"), imported.get("target.example"));
        assertEquals(2, imported.size());
        assertTrue(GroupHosts.fromImportedFile("dns:\n  use-hosts: true\nproxies: []", Arrays.asList("first.example")).isEmpty());
    }
    @Test public void limitsAliasDepthAndEntrySize() {
        StringBuilder cyclic = new StringBuilder();
        for (int i=0;i<18;i++) cyclic.append("n").append(i).append(".test: n").append(i+1).append(".test\n");
        assertThrows(IllegalArgumentException.class, () -> GroupHosts.parseHosts(cyclic.toString()));
        assertFalse(GroupHosts.isIp("300.1.1.1"));
        assertFalse(GroupHosts.isIp("example.com"));
        assertTrue(GroupHosts.isIp("2001:db8::1"));
    }
}
