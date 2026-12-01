package io.nekohasekai.sagernet.ui;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.stream.Stream;
import org.junit.Test;
import static org.junit.Assert.*;

/** Wiring only: behavioral target-policy tests and full ConfigBuilder tests live separately. */
public class GroupHostsUiWiringTest {
    private Path app() {
        for (Path path = Paths.get(System.getProperty("user.dir")); path != null; path = path.getParent()) {
            for (String suffix : new String[]{"", "app", "NekoBox/app"}) {
                Path candidate = path.resolve(suffix);
                if (Files.exists(candidate.resolve("src/main/java/io/nekohasekai/sagernet/ui/PrivateDnsDialogHelper.kt"))) return candidate;
            }
        }
        throw new AssertionError("app source missing");
    }
    private String source(String relative) throws Exception {
        return new String(Files.readAllBytes(app().resolve(relative)), StandardCharsets.UTF_8);
    }
    @Test public void defaultDohPageHasVisibleHostsEntryAndStableTitles() throws Exception {
        String helper = source("src/main/java/io/nekohasekai/sagernet/ui/PrivateDnsDialogHelper.kt");
        assertTrue(helper.contains("fun showForCurrentGroup(fragment: Fragment, hosts: Boolean = false"));
        assertTrue(helper.contains("GroupDnsTargetPolicy.current(groups, selectedId)"));
        assertTrue(helper.contains("setText(R.string.group_hosts_entry)"));
        assertTrue(helper.contains("setOnClickListener { showHostsManagerForGroup(activity, group.id, onSaved) }"));
        assertTrue(helper.contains("GroupHosts.nodeRelevantHosts(all, nodeDomains)"));
        String resources = source("src/main/res/values/group_hosts.xml");
        assertTrue(resources.contains("DoH and hosts"));
        assertTrue(resources.contains("Hosts mapping"));
    }
    @Test public void applicationSourceDoesNotReintroduceCaptureRestrictions() throws Exception {
        try (Stream<Path> files = Files.walk(app().resolve("src/main"))) {
            files.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".kt") || p.toString().endsWith(".java"))
                .forEach(p -> {
                    try {
                        String text = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
                        assertFalse(p.toString(), text.contains("FLAG_SECURE"));
                        assertFalse(p.toString(), text.contains("setRecentsScreenshotEnabled(false)"));
                        assertFalse(p.toString(), text.contains("SecureFlagPolicy.SecureOn"));
                    } catch (java.io.IOException e) { throw new AssertionError(e); }
                });
        }
    }
}
