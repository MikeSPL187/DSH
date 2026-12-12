package com.dsh.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class BranchTreeResolverTest {
    private fun msg(
        id: String,
        role: MessageRole,
        text: String,
        parentId: String? = null,
        branchIndex: Int = 0,
        createdAt: Long = 100L,
    ) = ChatMessage(
        hostId = DIRECT_HOST_ID,
        sessionId = "s1",
        messageId = id,
        role = role,
        content = text,
        seq = createdAt,
        createdAt = createdAt,
        parentMessageId = parentId,
        branchIndex = branchIndex,
    )

    @Test
    fun `resolves legacy v5 linear thread without parentMessageId`() {
        val list = listOf(
            msg("m1", MessageRole.USER, "Hello", parentId = null, createdAt = 1L),
            msg("m2", MessageRole.ASSISTANT, "Hi!", parentId = null, createdAt = 2L),
            msg("m3", MessageRole.USER, "Next", parentId = null, createdAt = 3L),
            msg("m4", MessageRole.ASSISTANT, "Answer", parentId = null, createdAt = 4L),
        )
        val resolved = BranchTreeResolver.resolve(list)
        assertEquals(listOf("m1", "m2", "m3", "m4"), resolved.map { it.message.messageId })
        assertEquals(listOf(1, 1, 1, 1), resolved.map { it.siblingCount })
    }

    @Test
    fun `resolves multi-branch conversation and switches active sibling subtree`() {
        val m1 = msg("u1", MessageRole.USER, "Explain Kotlin", parentId = null, branchIndex = 0, createdAt = 1L)
        val a1 = msg("a1", MessageRole.ASSISTANT, "Answer v1", parentId = "u1", branchIndex = 0, createdAt = 2L)
        val a2 = msg("a2", MessageRole.ASSISTANT, "Answer v2", parentId = "u1", branchIndex = 1, createdAt = 3L)
        val a3 = msg("a3", MessageRole.ASSISTANT, "Answer v3", parentId = "u1", branchIndex = 2, createdAt = 4L)
        val u2OnA1 = msg("u2", MessageRole.USER, "Follow up on v1", parentId = "a1", branchIndex = 0, createdAt = 5L)
        val u2OnA2 = msg("u2b", MessageRole.USER, "Follow up on v2", parentId = "a2", branchIndex = 0, createdAt = 6L)

        val all = listOf(m1, a1, a2, a3, u2OnA1, u2OnA2)

        // Default picks latest sibling (a3):
        val defaultResolved = BranchTreeResolver.resolve(all)
        assertEquals(listOf("u1", "a3"), defaultResolved.map { it.message.messageId })
        assertEquals(3, defaultResolved[1].siblingCount)
        assertEquals(2, defaultResolved[1].branchIndex)
        assertEquals(listOf("a1", "a2", "a3"), defaultResolved[1].siblingMessageIds)

        // Selecting a1 reveals u2OnA1:
        val branch1 = BranchTreeResolver.resolve(all, activeBranchByParent = mapOf("u1" to "a1"))
        assertEquals(listOf("u1", "a1", "u2"), branch1.map { it.message.messageId })
        assertEquals(0, branch1[1].branchIndex)

        // Selecting a2 reveals u2OnA2:
        val branch2 = BranchTreeResolver.resolve(all, activeBranchByParent = mapOf("u1" to "a2"))
        assertEquals(listOf("u1", "a2", "u2b"), branch2.map { it.message.messageId })
        assertEquals(1, branch2[1].branchIndex)
    }

    @Test
    fun `supports root-level branching when parentMessageId is null`() {
        val r1 = msg("r1", MessageRole.USER, "Prompt A", parentId = null, branchIndex = 0, createdAt = 1L)
        val r2 = msg("r2", MessageRole.USER, "Prompt B", parentId = null, branchIndex = 1, createdAt = 3L)
        val c1 = msg("c1", MessageRole.ASSISTANT, "Reply A", parentId = "r1", branchIndex = 0, createdAt = 2L)
        val c2 = msg("c2", MessageRole.ASSISTANT, "Reply B", parentId = "r2", branchIndex = 0, createdAt = 4L)

        val firstRoot = BranchTreeResolver.resolve(
            listOf(r1, r2, c1, c2),
            activeBranchByParent = mapOf(BranchTreeResolver.ROOT_PARENT_KEY to "r1"),
        )
        assertEquals(listOf("r1", "c1"), firstRoot.map { it.message.messageId })
        assertEquals(2, firstRoot[0].siblingCount)

        val secondRoot = BranchTreeResolver.resolve(
            listOf(r1, r2, c1, c2),
            activeBranchByParent = mapOf(BranchTreeResolver.ROOT_PARENT_KEY to "r2"),
        )
        assertEquals(listOf("r2", "c2"), secondRoot.map { it.message.messageId })
    }
}
