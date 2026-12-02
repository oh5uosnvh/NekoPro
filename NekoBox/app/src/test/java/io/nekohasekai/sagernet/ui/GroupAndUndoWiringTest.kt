package io.nekohasekai.sagernet.ui

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class GroupAndUndoWiringTest {
    private val app = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
        .flatMap { sequenceOf(it, File(it, "app"), File(it, "NekoBox/app")) }
        .first { File(it, "src/main/res/layout/layout_group.xml").isFile }

    private fun source(path: String) = File(app, "src/main/java/io/nekohasekai/sagernet/$path.kt").readText()

    @Test fun groupSnapshotIsPublishedOnlyByTheAttachedAdapter() {
        val fragment = source("ui/GroupFragment")
        val setup = fragment.substringAfter("override fun onViewCreated(").substringBefore("ItemTouchHelper(object")
        assertTrue(setup.indexOf("groupListView.adapter = groupAdapter") in 0 until setup.indexOf("adapter.reload()"))
        val reload = fragment.substringAfter("suspend fun reload()").substringBefore("override fun onCreateViewHolder")
        assertTrue(reload.contains("groupListView.adapter !== this@GroupAdapter"))
        assertTrue(reload.indexOf("groupList.addAll(groups)") in 0 until reload.indexOf("notifyDataSetChanged()"))
    }

    @Test fun savedUndoIsOfferedOnlyFromMenuActionsAndLiveUndoUsesTheBatchId() {
        val entries = listOf(
            Triple("ConfigurationFragment", "add_profile_menu", "nodes"),
            Triple("RouteFragment", "route_unified_actions", "routes"),
        )
        val action = Regex("\\.offerLatest\\(|\\.restore\\(DeleteUndoScope")
        for ((fragment, menu, scope) in entries) {
            val id = "action_recover_deleted_$scope"
            val call = source("ui/$fragment").lineSequence().map(String::trim).filter(action::containsMatchIn).single()
            assertTrue(call.startsWith("R.id.$id -> "))
            assertTrue(call.endsWith(".offerLatest(DeleteUndoScope.${scope.uppercase()})"))
            val items = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(File(app, "src/main/res/menu/$menu.xml")).getElementsByTagName("item")
            assertTrue((0 until items.length).any { (items.item(it) as Element).getAttribute("android:id") == "@+id/$id" })
        }
        assertFalse(action.containsMatchIn(source("ui/ConfigurationGroupActions")))
        assertFalse(action.containsMatchIn(source("ui/GroupFragment")))
        assertFalse(File(app, "src/main/res/menu/add_group_menu.xml").readText().contains("recover_deleted"))
        val snackbar = source("widget/DurableUndoSnackbar")
        val live = snackbar.substringAfter("fun show(").substringBefore("fun offerLatest(")
        assertTrue(live.contains("display(batch, message)"))
        assertTrue(live.contains("DurableDeleteManager.undo(batch.id)"))
        assertFalse(live.contains("DurableDeleteManager.latest("))
        assertTrue(snackbar.substringAfter("fun offerLatest(").contains("DurableDeleteManager.latest(scope)"))
    }
}
