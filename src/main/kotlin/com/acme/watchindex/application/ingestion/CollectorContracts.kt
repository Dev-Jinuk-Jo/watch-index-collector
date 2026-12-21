package com.acme.watchindex.application.ingestion

enum class CollectorKind {
    DETAIL_ADDRESSES,
    DETAIL_VALUES,
}

data class CollectorDefinition(
    val key: String,
    val version: String,
    val name: String,
    val allowedHosts: Set<String>,
    val configSchema: Map<String, Any>,
    val kind: CollectorKind = CollectorKind.DETAIL_ADDRESSES,
)
