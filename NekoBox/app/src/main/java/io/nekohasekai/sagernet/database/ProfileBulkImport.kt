package io.nekohasekai.sagernet.database

import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal object ProfileBulkImport {
    const val BATCH_SIZE = 128

    suspend fun insert(groupId: Long, beans: List<AbstractBean>) = withContext(Dispatchers.IO) {
        if (beans.isEmpty()) return@withContext emptyList()
        val job = currentCoroutineContext()
        val inserted = ArrayList<Long>(beans.size)
        SagerDatabase.instance.runInTransaction {
            check(SagerDatabase.groupDao.getById(groupId) != null)
            var order = SagerDatabase.proxyDao.nextOrder(groupId) ?: 1L
            for (start in beans.indices step BATCH_SIZE) {
                job.ensureActive()
                val end = minOf(start + BATCH_SIZE, beans.size)
                val entities = (start until end).map { index ->
                    val bean = beans[index]
                    bean.applyDefaultValues()
                    ProxyEntity(groupId = groupId, userOrder = order++).apply { putBean(bean) }
                }
                inserted.addAll(SagerDatabase.proxyDao.insertAndGetIds(entities))
            }
        }
        GroupManager.postReload(groupId)
        inserted.toList()
    }
}
