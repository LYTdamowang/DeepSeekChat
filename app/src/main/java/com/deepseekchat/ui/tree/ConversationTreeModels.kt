package com.deepseekchat.ui.tree

/**
 * Lightweight node input decoupled from Room/Android so tree layout and branch
 * resolution can be unit-tested directly on the JVM.
 */
data class TreeNodeInput(
    val id: String,
    val parentId: String?,
    val role: String,
    val preview: String,
    val timestamp: Long,
    val isHidden: Boolean = false,
    val isArchived: Boolean = false,
    val branchIndex: Int = 0,
    val model: String? = null,
    val agentStepCount: Int = 0,
    val agentBranchCount: Int = 1
)

data class TreeNodeLayout(
    val id: String,
    val parentId: String?,
    val role: String,
    val preview: String,
    val timestamp: Long,
    val isActive: Boolean,
    val depth: Int,
    val lane: Int,
    val childrenIds: List<String>,
    val siblingIds: List<String>,
    val model: String? = null,
    val agentStepCount: Int = 0,
    val agentBranchCount: Int = 1
)

data class TreeEdge(
    val fromId: String,
    val toId: String,
    val isActive: Boolean
)

data class ConversationTreeGraph(
    val nodes: List<TreeNodeLayout>,
    val edges: List<TreeEdge>,
    val maxDepth: Int,
    val maxLane: Int,
    val branchCount: Int
)

object ConversationTreeBuilder {

    fun build(
        rows: List<TreeNodeInput>,
        activeNodeIds: Set<String>
    ): ConversationTreeGraph {
        if (rows.isEmpty()) {
            return ConversationTreeGraph(
                nodes = emptyList(),
                edges = emptyList(),
                maxDepth = 0,
                maxLane = 0,
                branchCount = 0
            )
        }

        val rowById = rows.associateBy { it.id }
        val visibleRows = rows.filter { !it.isHidden && !it.isArchived }
        if (visibleRows.isEmpty()) {
            return ConversationTreeGraph(
                nodes = emptyList(),
                edges = emptyList(),
                maxDepth = 0,
                maxLane = 0,
                branchCount = 0
            )
        }

        fun visibleAncestorId(rawParentId: String?): String? {
            var currentId = rawParentId
            val visited = mutableSetOf<String>()
            while (currentId != null && visited.add(currentId)) {
                val parent = rowById[currentId] ?: return null
                if (!parent.isHidden && !parent.isArchived) return parent.id
                currentId = parent.parentId
            }
            return null
        }

        val effectiveParentById = visibleRows.associate { row ->
            row.id to visibleAncestorId(row.parentId)
        }

        val childrenByParent = visibleRows
            .groupBy { effectiveParentById[it.id] }
            .mapValues { (_, group) ->
                group.sortedWith(
                    compareByDescending<TreeNodeInput> { it.id in activeNodeIds }
                        .thenBy { it.branchIndex }
                        .thenBy { it.timestamp }
                )
            }

        val roots = childrenByParent[null].orEmpty()
        if (roots.isEmpty()) {
            return ConversationTreeGraph(
                nodes = emptyList(),
                edges = emptyList(),
                maxDepth = 0,
                maxLane = 0,
                branchCount = 0
            )
        }

        var nextLane = 0
        val layouts = mutableListOf<TreeNodeLayout>()
        val edges = mutableListOf<TreeEdge>()
        val visited = mutableSetOf<String>()

        fun assign(node: TreeNodeInput, parentId: String?, depth: Int, preferredLane: Int?): Int {
            if (!visited.add(node.id)) return preferredLane ?: 0
            val lane = preferredLane ?: nextLane++
            val children = childrenByParent[node.id].orEmpty()
            val siblings = childrenByParent[parentId].orEmpty().map { it.id }

            layouts.add(
                TreeNodeLayout(
                    id = node.id,
                    parentId = parentId,
                    role = node.role,
                    preview = node.preview,
                    timestamp = node.timestamp,
                    isActive = node.id in activeNodeIds,
                    depth = depth,
                    lane = lane,
                    childrenIds = children.map { it.id },
                    siblingIds = siblings,
                    model = node.model,
                    agentStepCount = node.agentStepCount,
                    agentBranchCount = node.agentBranchCount
                )
            )

            children.forEachIndexed { index, child ->
                val childLane = if (index == 0) lane else null
                val assignedChildLane = assign(child, node.id, depth + 1, childLane)
                if (index == 0 && assignedChildLane > nextLane - 1) {
                    nextLane = assignedChildLane + 1
                }
                edges.add(
                    TreeEdge(
                        fromId = node.id,
                        toId = child.id,
                        isActive = node.id in activeNodeIds && child.id in activeNodeIds
                    )
                )
            }
            return lane
        }

        roots.forEachIndexed { index, root ->
            val preferred = if (index == 0) 0.also { nextLane = 1 } else null
            assign(root, null, 0, preferred)
        }

        val maxDepth = layouts.maxOfOrNull { it.depth } ?: 0
        val maxLane = layouts.maxOfOrNull { it.lane } ?: 0
        val branchCount = layouts.count { it.childrenIds.isEmpty() }

        return ConversationTreeGraph(
            nodes = layouts,
            edges = edges,
            maxDepth = maxDepth,
            maxLane = maxLane,
            branchCount = branchCount
        )
    }
}
