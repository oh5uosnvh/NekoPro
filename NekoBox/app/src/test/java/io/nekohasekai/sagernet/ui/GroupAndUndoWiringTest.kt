package io.nekohasekai.sagernet.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupAndUndoWiringTest {
    private val app = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
        .flatMap { sequenceOf(it, File(it, "app"), File(it, "NekoBox/app")) }
        .first { File(it, "src/main/res/layout/layout_group.xml").isFile }

    private fun source(path: String) = File(app, "src/main/java/io/nekohasekai/sagernet/$path.kt").readText()

    @Test fun pickerOpensAtCurrentGroupBeforeTheFirstFrame() {
        val controller = source("ui/TopBarController")
        val show = controller.substringAfter("private inner class PickerSession").substringAfter("fun show()")
        val selected = show.indexOf("adapter.ids.indexOf(selectedItemGroupId())")
        val position = show.indexOf("layout.scrollToPositionWithOffset(position, 0)")
        assertTrue(selected >= 0 && position > selected && position < show.indexOf("popup.showAsDropDown("))
        assertFalse(controller.contains("pickerViewport"))
    }

    @Test fun groupSnapshotIsPublishedOnlyByTheAttachedAdapter() {
        val fragment = source("ui/GroupFragment")
        val setup = fragment.substringAfter("override fun onViewCreated(").substringBefore("touchHelper = ItemTouchHelper(")
        assertTrue(setup.indexOf("groupListView.adapter = groupAdapter") in 0 until setup.indexOf("adapter.reload()"))
        val reload = fragment.substringAfter("suspend fun reload()").substringBefore("override fun onCreateViewHolder")
        assertTrue(reload.contains("groupListView.adapter !== this@GroupAdapter"))
        assertTrue(reload.indexOf("snapshot = groups") in 0 until reload.indexOf("updateDisplayedGroups()"))
        val projection = fragment.substringAfter("fun updateDisplayedGroups()").substringBefore("override fun onCreateViewHolder")
        assertTrue(projection.indexOf("groupList.addAll(groups)") in 0 until projection.indexOf("notifyDataSetChanged()"))
    }

    @Test fun deletionHistoryIsGoneAndLiveUndoStillUsesTheBatchId() {
        for (menu in listOf("add_profile_menu", "route_unified_actions", "add_group_menu")) {
            assertFalse(File(app, "src/main/res/menu/$menu.xml").readText().contains("recover_deleted"))
        }
        val snackbar = source("widget/DurableUndoSnackbar")
        assertFalse(snackbar.contains("offerLatest"))
        assertTrue(snackbar.contains("DurableDeleteManager.undo(batch.id)"))
    }

    @Test fun routeToolbarReusesGroupIconAndOffersFourActionsInOrder() {
        fun resource(path: String) = File(app, "src/main/res/$path.xml").readText()
        val icon = "@drawable/ic_av_playlist_add"
        assertTrue(resource("menu/add_group_menu").contains(icon))
        assertTrue(resource("menu/route_unified").contains(icon))
        val ids = Regex("android:id=\"@\\+id/(\\w+)\"")
            .findAll(resource("menu/route_unified_actions")).map { it.groupValues[1] }.toList()
        assertEquals(listOf("action_manage_assets", "action_update_builtin_routes", "action_new_route", "action_reset_route"), ids)
        assertFalse(resource("xml/route_preferences").contains("route_rule_url_help"))
        assertFalse(resource("xml/global_preferences").contains("showBottomBar"))
        assertTrue(source("ui/MainActivity").contains("vpnControlBar.isVisible = fragment is ConfigurationFragment"))
    }
}
