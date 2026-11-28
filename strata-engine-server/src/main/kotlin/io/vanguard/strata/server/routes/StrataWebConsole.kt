package io.vanguard.strata.server.routes

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLParameter
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.vanguard.strata.contracts.ChainAuditReport
import io.vanguard.strata.contracts.ChecklistFieldSchema
import io.vanguard.strata.contracts.InspectionLedgerRecord
import io.vanguard.strata.contracts.LedgerHasher
import io.vanguard.strata.contracts.StructureSummary
import io.vanguard.strata.server.db.DatabaseFactory
import io.vanguard.strata.server.db.StrataRepositories

private const val HASH_PREVIEW_LEN = 16
private const val COORD_DECIMALS = 4

private data class ConsoleViewModel(
    val dbReady: Boolean,
    val migrationsCount: Int,
    val allRegions: List<String>,
    val activeRegion: String?,
    val searchQuery: String,
    val structures: List<StructureSummary>,
    val selected: StructureSummary?,
    val chain: List<InspectionLedgerRecord>,
    val auditReport: ChainAuditReport?
)

fun Route.registerWebConsoleRoutes(
    databaseFactory: DatabaseFactory,
    repositories: StrataRepositories
) {
    head("/") {
        call.respond(HttpStatusCode.OK)
    }

    get("/") {
        val allStructures = repositories.listStructures(modifiedSinceEpoch = null, region = null)
        val regions = allStructures.map { it.region }.distinct().sorted()
        val activeRegion = call.request.queryParameters["region"]?.trim()?.takeIf { it.isNotEmpty() }
        val searchQuery = call.request.queryParameters["q"]?.trim().orEmpty()
        val filtered = filterStructures(allStructures, activeRegion, searchQuery)

        val requestedAssetId = call.request.queryParameters["asset"]?.trim()
        val selected = filtered.firstOrNull { it.structureId == requestedAssetId } ?: filtered.firstOrNull()
        val chain = if (selected != null) repositories.getChainForStructure(selected.structureId) else emptyList()
        val auditReport = if (selected != null) LedgerHasher.verifyChain(selected.structureId, chain) else null
        val dbReady = runCatching { databaseFactory.isReady() }.getOrDefault(false)

        val model = ConsoleViewModel(
            dbReady = dbReady,
            migrationsCount = databaseFactory.appliedMigrationsCount,
            allRegions = regions,
            activeRegion = activeRegion,
            searchQuery = searchQuery,
            structures = filtered,
            selected = selected,
            chain = chain,
            auditReport = auditReport
        )
        call.respondText(renderConsolePage(model), ContentType.Text.Html, HttpStatusCode.OK)
    }
}

private fun filterStructures(
    structures: List<StructureSummary>,
    region: String?,
    query: String
): List<StructureSummary> = structures.filter { asset ->
    val matchesRegion = region == null || asset.region.equals(region, ignoreCase = true)
    val matchesQuery = query.isEmpty() ||
        asset.structureCode.contains(query, ignoreCase = true) ||
        asset.title.contains(query, ignoreCase = true) ||
        asset.region.contains(query, ignoreCase = true) ||
        asset.category.name.contains(query, ignoreCase = true)
    matchesRegion && matchesQuery
}

private fun renderConsolePage(model: ConsoleViewModel): String = buildString {
    appendLine("<!DOCTYPE html>")
    appendLine("<html lang=\"en\">")
    appendLine("<head>")
    appendLine("<meta charset=\"UTF-8\">")
    appendLine("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">")
    appendLine("<title>Vanguard Strata — Structural Inspection Console</title>")
    appendLine("<link rel=\"preconnect\" href=\"https://fonts.googleapis.com\">")
    appendLine("<link rel=\"preconnect\" href=\"https://fonts.gstatic.com\" crossorigin>")
    appendLine(FONT_STYLESHEET_LINK)
    appendLine("<style>")
    appendLine(CONSOLE_STYLES)
    appendLine("</style>")
    appendLine("</head>")
    appendLine("<body>")
    appendLine(renderTopBar())
    appendLine("<main class=\"page\">")
    appendLine(renderHeroAndFilters(model))
    appendLine("<div class=\"workspace\" id=\"assets\">")
    appendLine(renderAssetRail(model))
    appendLine(renderAssetDetailPane(model))
    appendLine("</div>")
    appendLine(renderEndpointsSection())
    appendLine("</main>")
    appendLine(renderFooter(model.dbReady, model.migrationsCount))
    appendLine("</body>")
    appendLine("</html>")
}

private fun renderTopBar(): String = """
    <header class="topbar">
      <div class="topbar-inner">
        <a class="brand" href="/">Vanguard Strata</a>
        <nav class="nav" aria-label="Primary">
          <a href="#assets">Assets</a>
          <a href="#schema">Checklist Schema</a>
          <a href="#audit-chain">Audit Chain</a>
          <a href="#endpoints">Endpoints</a>
        </nav>
        <a class="primary-btn" href="/health/ready">Health Check</a>
      </div>
    </header>
""".trimIndent()

private fun renderHeroAndFilters(model: ConsoleViewModel): String = buildString {
    val dbLabel = if (model.dbReady) "Storage Ready (Migration V${model.migrationsCount})" else "Storage Unavailable"
    val leadText = "$dbLabel &middot; ${model.structures.size} structures visible " +
        "&middot; SHA-256 hash-chained records"
    appendLine("<section class=\"intro\">")
    appendLine("  <div class=\"intro-copy\">")
    appendLine("    <h1>Civil Infrastructure Inspection Ledger</h1>")
    appendLine("    <p class=\"lead\">$leadText</p>")
    appendLine("  </div>")
    appendLine("  <div class=\"toolbar\">")
    appendLine(renderRegionTabs(model.allRegions, model.activeRegion, model.searchQuery))
    appendLine(renderSearchForm(model.activeRegion, model.searchQuery))
    appendLine("  </div>")
    appendLine("</section>")
}

private fun renderRegionTabs(
    regions: List<String>,
    activeRegion: String?,
    searchQuery: String
): String = buildString {
    val allClass = if (activeRegion == null) "seg-btn active" else "seg-btn"
    appendLine("<div class=\"segmented\" role=\"navigation\" aria-label=\"Corridor filter\">")
    appendLine("  <a class=\"$allClass\" href=\"${buildFilterUrl(null, searchQuery, null)}\">All Corridors</a>")
    regions.forEach { region ->
        val tabClass = if (region.equals(activeRegion, ignoreCase = true)) "seg-btn active" else "seg-btn"
        val href = buildFilterUrl(region, searchQuery, null)
        appendLine("  <a class=\"$tabClass\" href=\"$href\">${escapeHtml(formatRegionLabel(region))}</a>")
    }
    appendLine("</div>")
}

private fun renderSearchForm(activeRegion: String?, searchQuery: String): String = buildString {
    appendLine("<form class=\"search-form\" method=\"get\" action=\"/\" role=\"search\">")
    if (activeRegion != null) {
        appendLine("  <input type=\"hidden\" name=\"region\" value=\"${escapeHtml(activeRegion)}\">")
    }
    appendLine("  <label class=\"sr-only\" for=\"asset-search\">Search structures</label>")
    appendLine("  <input id=\"asset-search\" class=\"search-input\" type=\"search\" name=\"q\" " +
        "value=\"${escapeHtml(searchQuery)}\" placeholder=\"Filter by code, title, or type\">")
    appendLine("  <button class=\"secondary-btn\" type=\"submit\">Filter</button>")
    appendLine("</form>")
}

private fun renderAssetRail(model: ConsoleViewModel): String = buildString {
    appendLine("<aside class=\"rail\" aria-label=\"Infrastructure assets\">")
    appendLine("  <div class=\"section-head\">")
    appendLine("    <h2>Monitored Assets</h2>")
    appendLine("    <span class=\"mono muted\">${model.structures.size}</span>")
    appendLine("  </div>")
    if (model.structures.isEmpty()) {
        appendLine("  <div class=\"empty-state\">")
        appendLine("    <p>No structures match the active corridor or search filter.</p>")
        appendLine("    <a class=\"secondary-btn\" href=\"/\">Reset Filters</a>")
        appendLine("  </div>")
    } else {
        appendLine("  <div class=\"asset-list\">")
        model.structures.forEach { asset ->
            val isSelected = asset.structureId == model.selected?.structureId
            val itemClass = if (isSelected) "asset-item active" else "asset-item"
            val href = buildFilterUrl(model.activeRegion, model.searchQuery, asset.structureId)
            val lat = LedgerHasher.formatFixed(asset.centerLatitude, COORD_DECIMALS)
            val lon = LedgerHasher.formatFixed(asset.centerLongitude, COORD_DECIMALS)
            val tip = if (asset.latestRecordHash == LedgerHasher.GENESIS_HASH) {
                "Genesis"
            } else {
                asset.latestRecordHash.take(HASH_PREVIEW_LEN)
            }
            appendLine("    <a class=\"$itemClass\" href=\"$href\">")
            appendLine("      <div class=\"asset-kicker mono\">")
            appendLine("        <span>${escapeHtml(asset.structureCode)} &middot; ${formatCategory(asset.category.name)}</span>")
            appendLine("        <span>v${asset.authoritativeVersion}</span>")
            appendLine("      </div>")
            val regionText = escapeHtml(formatRegionLabel(asset.region))
            appendLine("      <div class=\"asset-title\">${escapeHtml(asset.title)}</div>")
            appendLine("      <div class=\"asset-meta mono\">$regionText &middot; $lat, $lon &middot; $tip</div>")
            appendLine("    </a>")
        }
        appendLine("  </div>")
    }
    appendLine("</aside>")
}

private fun renderAssetDetailPane(model: ConsoleViewModel): String = buildString {
    appendLine("<section class=\"detail\">")
    val selected = model.selected
    if (selected == null) {
        appendLine("  <div class=\"empty-state\">")
        appendLine("    <h2>No Asset Selected</h2>")
        appendLine("    <p>Clear active filters to inspect seeded civil infrastructure assets and ledger records.</p>")
        appendLine("    <a class=\"primary-btn\" href=\"/\">Show All Assets</a>")
        appendLine("  </div>")
        appendLine("</section>")
        return@buildString
    }

    val chainVerified = model.auditReport?.allValid != false
    val auditLabel = if (chainVerified) "SHA-256 Chain Verified" else "Integrity Break Detected"
    val lat = LedgerHasher.formatFixed(selected.centerLatitude, COORD_DECIMALS)
    val lon = LedgerHasher.formatFixed(selected.centerLongitude, COORD_DECIMALS)

    appendLine("  <div class=\"detail-header\">")
    appendLine("    <div class=\"meta-line mono\">")
    appendLine("      <span>${escapeHtml(selected.structureCode)}</span>")
    appendLine("      <span aria-hidden=\"true\">&middot;</span>")
    appendLine("      <span>${formatCategory(selected.category.name)}</span>")
    appendLine("      <span aria-hidden=\"true\">&middot;</span>")
    appendLine("      <span>${escapeHtml(formatRegionLabel(selected.region))}</span>")
    appendLine("      <span aria-hidden=\"true\">&middot;</span>")
    appendLine("      <span>$lat, $lon</span>")
    appendLine("    </div>")
    appendLine("    <div class=\"detail-title-row\">")
    appendLine("      <h2>${escapeHtml(selected.title)}</h2>")
    appendLine("      <span class=\"audit-state mono\">$auditLabel</span>")
    appendLine("    </div>")
    appendLine("  </div>")

    appendLine("  <div class=\"kpi-strip\">")
    appendLine(renderKpi("Authoritative Version", "v${selected.authoritativeVersion}"))
    appendLine(renderKpi("Committed Blocks", "${model.chain.size}"))
    appendLine(renderKpi("Checklist Fields", "${selected.checklistSchema.size}"))
    appendLine("  </div>")

    appendLine(renderSchemaTable(selected.checklistSchema))
    appendLine(renderChainTable(model.chain))
    appendLine("</section>")
}

private fun renderKpi(label: String, value: String): String =
    "    <div class=\"kpi\"><div class=\"kpi-label\">$label</div><div class=\"kpi-val mono\">$value</div></div>"

private fun renderSchemaTable(fields: List<ChecklistFieldSchema>): String = buildString {
    appendLine("  <div class=\"block\" id=\"schema\">")
    appendLine("    <div class=\"section-head\">")
    appendLine("      <h3>Polymorphic Checklist Schema</h3>")
    appendLine("      <span class=\"mono muted\">${fields.size} fields</span>")
    appendLine("    </div>")
    appendLine("    <table class=\"data-table\">")
    appendLine("      <thead><tr><th>Field</th><th>Constraint</th><th class=\"num\">Requirement</th></tr></thead>")
    appendLine("      <tbody>")
    fields.forEach { field ->
        val spec = when (field) {
            is ChecklistFieldSchema.SliderField -> "Slider (${field.minValue}..${field.maxValue} ${field.unitSuffix})"
            is ChecklistFieldSchema.SegmentedGradeField -> "Grade (${field.options.size} options)"
            is ChecklistFieldSchema.HazardToggleField -> "Hazard Toggle"
            is ChecklistFieldSchema.TextNoteField -> "Text Note (max ${field.maxLength})"
        }
        val reqLabel = if (field.required) "Required" else "Optional"
        appendLine("        <tr>")
        appendLine("          <td>${escapeHtml(field.label)}</td>")
        appendLine("          <td class=\"mono muted\">${escapeHtml(spec)}</td>")
        appendLine("          <td class=\"num mono\">$reqLabel</td>")
        appendLine("        </tr>")
    }
    appendLine("      </tbody>")
    appendLine("    </table>")
    appendLine("  </div>")
}

private fun renderChainTable(chain: List<InspectionLedgerRecord>): String = buildString {
    appendLine("  <div class=\"block\" id=\"audit-chain\">")
    appendLine("    <div class=\"section-head\">")
    appendLine("      <h3>SHA-256 Audit Ledger Chain</h3>")
    appendLine("      <span class=\"mono muted\">${chain.size} blocks</span>")
    appendLine("    </div>")
    if (chain.isEmpty()) {
        appendLine("    <div class=\"genesis-row mono\">")
        appendLine("      <span>Genesis Anchor &middot; 00000000000000000000000000000000</span>")
        appendLine("      <span>Awaiting first sealed field inspection</span>")
        appendLine("    </div>")
    } else {
        appendLine("    <table class=\"data-table\">")
        appendLine("      <thead><tr><th>Revision</th><th>Record ID</th><th>Inspector</th>" +
            "<th class=\"num\">Pins</th><th class=\"num\">SHA-256 Digest</th></tr></thead>")
        appendLine("      <tbody>")
        chain.forEach { rec ->
            appendLine("        <tr>")
            appendLine("          <td class=\"mono\">v${rec.version}</td>")
            appendLine("          <td class=\"mono\">${escapeHtml(rec.recordId)}</td>")
            appendLine("          <td>${escapeHtml(rec.inspectorName)}</td>")
            appendLine("          <td class=\"num mono\">${rec.pins.size}</td>")
            appendLine("          <td class=\"num mono muted\">${escapeHtml(rec.recordHash.take(HASH_PREVIEW_LEN))}</td>")
            appendLine("        </tr>")
        }
        appendLine("      </tbody>")
        appendLine("    </table>")
    }
    appendLine("  </div>")
}

private fun renderEndpointsSection(): String = """
    <section class="endpoints" id="endpoints">
      <div class="section-head">
        <h2>Service API Surface</h2>
        <span class="mono muted">Ktor Netty &middot; JSON + WebSocket</span>
      </div>
      <div class="endpoint-grid mono">
        <div class="ep-row"><span class="ep-method">POST</span><span>/api/v1/auth/login</span><span class="muted">JWT + Refresh Token Rotation</span></div>
        <div class="ep-row"><span class="ep-method">GET</span><span>/api/v1/structures</span><span class="muted">Delta &amp; Corridor Asset Sync</span></div>
        <div class="ep-row"><span class="ep-method">POST</span><span>/api/v1/media/upload</span><span class="muted">8 KB Stream + X-Content-SHA256</span></div>
        <div class="ep-row"><span class="ep-method">POST</span><span>/api/v1/ledger/sync</span><span class="muted">RepeatableRead + HTTP 409 Lock</span></div>
        <div class="ep-row"><span class="ep-method">GET</span><span>/api/v1/ledger/{structureId}/chain</span><span class="muted">Genesis-to-Tip Audit Verification</span></div>
        <div class="ep-row"><span class="ep-method">WS</span><span>/ws/v1/command-stream</span><span class="muted">Live Field Commits &amp; Hazard Broadcast</span></div>
      </div>
    </section>
""".trimIndent()

private fun renderFooter(dbReady: Boolean, migrationsCount: Int): String {
    val dbState = if (dbReady) "Database Ready (V$migrationsCount)" else "Database Unavailable"
    return """
        <footer class="footer">
          <div class="footer-inner">
            <span>Vanguard Strata &middot; Pure Kotlin Civil Infrastructure Telemetry</span>
            <span class="mono">$dbState &middot; <a href="/health/live">Liveness</a> &middot; <a href="/health/ready">Readiness</a></span>
          </div>
        </footer>
    """.trimIndent()
}

private fun buildFilterUrl(region: String?, query: String, assetId: String?): String {
    val params = buildList {
        if (!region.isNullOrBlank()) add("region=${region.encodeURLParameter()}")
        if (query.isNotBlank()) add("q=${query.encodeURLParameter()}")
        if (!assetId.isNullOrBlank()) add("asset=${assetId.encodeURLParameter()}")
    }
    return if (params.isEmpty()) "/" else "/?${params.joinToString("&")}"
}

private fun formatRegionLabel(raw: String): String =
    raw.split('-').joinToString(" ") { part ->
        part.lowercase().replaceFirstChar { it.uppercase() }
    }

private fun formatCategory(raw: String): String =
    raw.split('_').joinToString(" ") { part ->
        part.lowercase().replaceFirstChar { it.uppercase() }
    }

private fun escapeHtml(raw: String): String = buildString(raw.length) {
    for (ch in raw) {
        when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&#39;")
            else -> append(ch)
        }
    }
}

private const val FONT_STYLESHEET_LINK =
    "<link rel=\"stylesheet\" href=\"https://fonts.googleapis.com/css2?family=" +
        "IBM+Plex+Mono:wght@400;500;600&family=Plus+Jakarta+Sans:wght@400;500;600;700&display=swap\">"

private val CONSOLE_STYLES = """
    *, *::before, *::after { box-sizing: border-box; margin: 0; padding: 0; }
    html { scroll-behavior: smooth; }
    body {
      background: #F5F5F7;
      color: #0A0A0A;
      font-family: "Plus Jakarta Sans", -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif;
      font-size: 14px;
      line-height: 1.5;
      -webkit-font-smoothing: antialiased;
    }
    .sr-only {
      position: absolute; width: 1px; height: 1px; padding: 0; margin: -1px;
      overflow: hidden; clip: rect(0, 0, 0, 0); white-space: nowrap; border: 0;
    }
    .mono {
      font-family: "IBM Plex Mono", ui-monospace, SFMono-Regular, Menlo, monospace;
      font-variant-numeric: tabular-nums;
    }
    .muted { color: #71717A; }
    .topbar {
      background: #FFFFFF;
      border-bottom: 1px solid #E4E4E7;
      position: sticky;
      top: 0;
      z-index: 20;
    }
    .topbar-inner {
      max-width: 1280px;
      margin: 0 auto;
      padding: 14px 28px;
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 32px;
    }
    .brand {
      font-size: 16px;
      font-weight: 700;
      letter-spacing: -0.02em;
      color: #0A0A0A;
      text-decoration: none;
      white-space: nowrap;
      flex-shrink: 0;
    }
    .nav {
      display: flex;
      align-items: center;
      gap: 24px;
    }
    .nav a {
      color: #52525B;
      text-decoration: none;
      font-size: 13.5px;
      font-weight: 500;
      white-space: nowrap;
      flex-shrink: 0;
      transition: color 140ms ease;
    }
    .nav a:hover { color: #0A0A0A; text-decoration: underline; text-underline-offset: 4px; }
    .primary-btn {
      display: inline-flex;
      align-items: center;
      justify-content: center;
      background: #0A0A0A;
      color: #FFFFFF;
      text-decoration: none;
      border: 1px solid #0A0A0A;
      border-radius: 5px;
      padding: 8px 16px;
      font-size: 13px;
      font-weight: 600;
      white-space: nowrap;
      flex-shrink: 0;
      transition: background 140ms ease;
    }
    .primary-btn:hover { background: #27272A; }
    .secondary-btn {
      display: inline-flex;
      align-items: center;
      justify-content: center;
      background: #FFFFFF;
      color: #0A0A0A;
      text-decoration: none;
      border: 1px solid #D4D4D8;
      border-radius: 5px;
      padding: 8px 14px;
      font-size: 13px;
      font-weight: 600;
      cursor: pointer;
      white-space: nowrap;
      transition: border-color 140ms ease, background 140ms ease;
    }
    .secondary-btn:hover { border-color: #0A0A0A; background: #F4F4F5; }
    .page {
      max-width: 1280px;
      margin: 0 auto;
      padding: 28px 28px 40px;
      display: flex;
      flex-direction: column;
      gap: 24px;
    }
    .intro {
      display: flex;
      flex-direction: column;
      gap: 18px;
      padding-bottom: 20px;
      border-bottom: 1px solid #E4E4E7;
    }
    .intro h1 {
      font-size: 26px;
      font-weight: 700;
      letter-spacing: -0.025em;
      color: #0A0A0A;
      text-wrap: balance;
    }
    .lead { color: #52525B; font-size: 14px; margin-top: 4px; }
    .toolbar {
      display: flex;
      align-items: center;
      justify-content: space-between;
      flex-wrap: wrap;
      gap: 12px;
    }
    .segmented {
      display: inline-flex;
      align-items: center;
      gap: 4px;
      padding: 4px;
      background: #E9E9EC;
      border-radius: 6px;
      flex-wrap: wrap;
    }
    .seg-btn {
      text-decoration: none;
      color: #52525B;
      padding: 6px 12px;
      border-radius: 4px;
      font-size: 12.5px;
      font-weight: 600;
      white-space: nowrap;
      transition: color 140ms ease, background 140ms ease;
    }
    .seg-btn:hover { color: #0A0A0A; }
    .seg-btn.active { background: #FFFFFF; color: #0A0A0A; }
    .search-form { display: flex; align-items: center; gap: 8px; }
    .search-input {
      background: #FFFFFF;
      border: 1px solid #D4D4D8;
      border-radius: 5px;
      padding: 8px 12px;
      font-size: 13px;
      color: #0A0A0A;
      min-width: 240px;
      outline: none;
    }
    .search-input:focus { border-color: #0A0A0A; }
    .workspace {
      display: grid;
      grid-template-columns: 360px minmax(0, 1fr);
      gap: 20px;
      align-items: start;
    }
    .rail, .detail, .endpoints {
      background: #FFFFFF;
      border: 1px solid #E4E4E7;
      border-radius: 6px;
      padding: 20px;
    }
    .section-head {
      display: flex;
      align-items: center;
      justify-content: space-between;
      padding-bottom: 12px;
      margin-bottom: 14px;
      border-bottom: 1px solid #F0F0F2;
    }
    .section-head h2, .section-head h3 {
      font-size: 14px;
      font-weight: 600;
      color: #0A0A0A;
    }
    .asset-list { display: flex; flex-direction: column; gap: 8px; }
    .asset-item {
      display: block;
      text-decoration: none;
      color: inherit;
      padding: 12px 14px;
      border: 1px solid #E4E4E7;
      border-radius: 5px;
      background: #FFFFFF;
      transition: border-color 140ms ease, background 140ms ease;
    }
    .asset-item:hover { border-color: #A1A1AA; background: #FAFAFA; }
    .asset-item.active { border-color: #0A0A0A; background: #F5F5F7; }
    .asset-kicker {
      display: flex;
      justify-content: space-between;
      font-size: 11.5px;
      color: #52525B;
      margin-bottom: 4px;
    }
    .asset-title { font-size: 14px; font-weight: 600; color: #0A0A0A; margin-bottom: 4px; }
    .asset-meta { font-size: 11.5px; color: #71717A; }
    .detail-header { padding-bottom: 16px; border-bottom: 1px solid #F0F0F2; }
    .meta-line { display: flex; flex-wrap: wrap; gap: 8px; font-size: 12px; color: #52525B; margin-bottom: 6px; }
    .detail-title-row {
      display: flex;
      align-items: baseline;
      justify-content: space-between;
      flex-wrap: wrap;
      gap: 12px;
    }
    .detail-title-row h2 { font-size: 20px; font-weight: 700; letter-spacing: -0.02em; color: #0A0A0A; }
    .audit-state { font-size: 12px; font-weight: 600; color: #0A0A0A; }
    .kpi-strip {
      display: grid;
      grid-template-columns: repeat(3, minmax(0, 1fr));
      gap: 16px;
      padding: 18px 0;
      border-bottom: 1px solid #F0F0F2;
    }
    .kpi-label { font-size: 12px; color: #71717A; margin-bottom: 4px; }
    .kpi-val { font-size: 22px; font-weight: 600; color: #0A0A0A; }
    .block { padding-top: 20px; }
    .data-table { width: 100%; border-collapse: collapse; font-size: 13px; }
    .data-table th {
      text-align: left;
      font-size: 11.5px;
      font-weight: 600;
      color: #71717A;
      padding: 8px 10px;
      border-bottom: 1px solid #E4E4E7;
    }
    .data-table td {
      padding: 10px;
      border-bottom: 1px solid #F4F4F5;
      color: #0A0A0A;
    }
    .data-table tr:last-child td { border-bottom: none; }
    .data-table .num { text-align: right; }
    .genesis-row {
      display: flex;
      justify-content: space-between;
      flex-wrap: wrap;
      gap: 8px;
      padding: 12px 14px;
      background: #F5F5F7;
      border-radius: 5px;
      font-size: 12px;
      color: #52525B;
    }
    .endpoint-grid { display: flex; flex-direction: column; }
    .ep-row {
      display: grid;
      grid-template-columns: 64px 280px 1fr;
      gap: 12px;
      padding: 10px 4px;
      border-bottom: 1px solid #F4F4F5;
      font-size: 12.5px;
      align-items: center;
    }
    .ep-row:last-child { border-bottom: none; }
    .ep-method { font-weight: 600; color: #0A0A0A; }
    .empty-state {
      display: flex;
      flex-direction: column;
      align-items: flex-start;
      gap: 10px;
      padding: 12px 0;
      color: #52525B;
    }
    .footer { border-top: 1px solid #E4E4E7; background: #FFFFFF; }
    .footer-inner {
      max-width: 1280px;
      margin: 0 auto;
      padding: 16px 28px;
      display: flex;
      justify-content: space-between;
      flex-wrap: wrap;
      gap: 10px;
      font-size: 12px;
      color: #71717A;
    }
    .footer a { color: #0A0A0A; text-decoration: none; }
    .footer a:hover { text-decoration: underline; }
    @media (max-width: 960px) {
      .workspace { grid-template-columns: 1fr; }
      .nav { display: none; }
      .ep-row { grid-template-columns: 56px 1fr; }
      .ep-row .muted { grid-column: 1 / -1; }
    }
""".trimIndent()
