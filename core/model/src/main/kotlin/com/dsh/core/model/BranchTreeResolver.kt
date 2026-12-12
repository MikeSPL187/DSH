package com.dsh.core.model

/**
 * Разрешает дерево ветвлений сообщений (`parentMessageId` / `branchIndex`) в линейную активную ветку
 * с метаданными `< k / n >` для каждого сообщения, сохраняя совместимость с линейными сообщениями v5 (`parentMessageId == null`).
 */
object BranchTreeResolver {
    const val ROOT_PARENT_KEY = "__root__"

    fun parentKeyFor(parentMessageId: String?): String = parentMessageId ?: ROOT_PARENT_KEY

    fun parentKeyOf(parentMessageId: String?): String = parentKeyFor(parentMessageId)

    /**
     * Вычислить эффективного родителя для каждого сообщения (восстанавливает цепочку для старых сообщений v5,
     * у которых `parentMessageId == null` и `branchIndex == 0`).
     */
    fun effectiveParentMap(messages: List<ChatMessage>): Map<String, String?> {
        if (messages.isEmpty()) return emptyMap()
        val sorted = messages.sortedWith(CHRONO_ORDER)
        val explicitParents = sorted.mapNotNull { it.parentMessageId }.toSet()
        val result = HashMap<String, String?>(sorted.size)
        var prevNullParentMsg: ChatMessage? = null
        for (msg in sorted) {
            val explicit = msg.parentMessageId
            if (explicit != null) {
                result[msg.messageId] = explicit
            } else {
                val prev = prevNullParentMsg
                val canChainToPrev = prev != null &&
                    msg.branchIndex == 0 &&
                    (prev.messageId !in explicitParents ||
                        (prev.role == MessageRole.USER && msg.role == MessageRole.ASSISTANT))
                result[msg.messageId] = if (canChainToPrev) prev!!.messageId else null
                prevNullParentMsg = msg
            }
        }
        return result
    }

    /**
     * Построить активную линейную цепочку сообщений.
     *
     * @param activeBranchByParent карта `parentKey -> messageId` выбранного пользователем дочернего сообщения.
     * @param activeIds множество `messageId`, отмеченных активными (например `isActiveBranch == 1` из БД),
     *   используется как fallback, если для родителя нет записи в [activeBranchByParent].
     */
    fun resolve(
        messages: List<ChatMessage>,
        activeBranchByParent: Map<String, String> = emptyMap(),
        activeIds: Set<String> = emptySet(),
    ): List<BranchResolvedMessage> {
        if (messages.isEmpty()) return emptyList()
        val parentByMsgId = effectiveParentMap(messages)
        val knownIds = messages.asSequence().map { it.messageId }.toHashSet()

        val childrenByParent = HashMap<String, MutableList<ChatMessage>>()
        for (msg in messages) {
            val resolvedParent = parentByMsgId[msg.messageId]?.takeIf { it in knownIds && it != msg.messageId }
            val key = parentKeyFor(resolvedParent)
            childrenByParent.getOrPut(key) { ArrayList(2) }.add(msg)
        }
        childrenByParent.values.forEach { siblings -> siblings.sortWith(SIBLING_ORDER) }

        val out = ArrayList<BranchResolvedMessage>(messages.size)
        val visited = HashSet<String>(messages.size)
        var currentParentKey = ROOT_PARENT_KEY

        while (true) {
            val siblings = childrenByParent[currentParentKey] ?: break
            if (siblings.isEmpty()) break

            val selectedId = activeBranchByParent[currentParentKey]
            val chosenIndex = selectIndex(siblings, selectedId, activeIds)
            val chosen = siblings[chosenIndex]
            if (!visited.add(chosen.messageId)) break

            out.add(
                BranchResolvedMessage(
                    message = chosen,
                    branchIndex = chosenIndex,
                    siblingCount = siblings.size,
                    siblingMessageIds = siblings.map { it.messageId },
                    parentKey = currentParentKey,
                ),
            )
            currentParentKey = chosen.messageId
        }
        return out
    }

    private fun selectIndex(
        siblings: List<ChatMessage>,
        selectedId: String?,
        activeIds: Set<String>,
    ): Int {
        if (selectedId != null) {
            val idx = siblings.indexOfFirst { it.messageId == selectedId }
            if (idx >= 0) return idx
        }
        if (activeIds.isNotEmpty()) {
            val idx = siblings.indexOfLast { it.messageId in activeIds }
            if (idx >= 0) return idx
        }
        return siblings.lastIndex
    }

    private val CHRONO_ORDER = compareBy<ChatMessage>(
        { it.createdAt },
        { it.seq },
        { it.messageId },
    )

    private val SIBLING_ORDER = compareBy<ChatMessage>(
        { it.branchIndex },
        { it.createdAt },
        { it.seq },
        { it.messageId },
    )
}
