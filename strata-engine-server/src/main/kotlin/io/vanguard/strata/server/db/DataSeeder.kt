package io.vanguard.strata.server.db

import io.vanguard.strata.contracts.ChecklistFieldSchema
import io.vanguard.strata.contracts.CreateStructureRequest
import io.vanguard.strata.contracts.StructureCategory
import io.vanguard.strata.contracts.UserRole
import io.vanguard.strata.server.security.AuthService
import io.vanguard.strata.server.security.PureKotlinPasswordHasher

class DataSeeder(
    private val repositories: StrataRepositories,
    private val passwordHasher: PureKotlinPasswordHasher
) {
    suspend fun seedIfEmpty() {
        repositories.createUserIfMissing(
            userId = AuthService.DEMO_INSPECTOR_ID,
            email = AuthService.DEMO_INSPECTOR_EMAIL,
            passwordHash = passwordHasher.hashPassword(AuthService.DEMO_DEFAULT_PASSWORD),
            fullName = "Eng. Tariq Rahman",
            role = UserRole.INSPECTOR
        )
        repositories.createUserIfMissing(
            userId = AuthService.DEMO_SUPERVISOR_ID,
            email = AuthService.DEMO_SUPERVISOR_EMAIL,
            passwordHash = passwordHasher.hashPassword(SUPERVISOR_DEMO_PASSWORD),
            fullName = "Chief Eng. Nadia Karim",
            role = UserRole.SUPERVISOR
        )

        if (repositories.listStructures().isNotEmpty()) {
            return
        }

        defaultSeedStructures().forEach { req ->
            repositories.createStructure(req)
        }
    }

    private fun defaultSeedStructures(): List<CreateStructureRequest> = listOf(
        CreateStructureRequest(
            structureCode = "BR-204",
            title = "Padma Approach Viaduct — Pier Cap P14",
            category = StructureCategory.VIADUCT,
            region = "SOUTH-CORRIDOR",
            centerLatitude = 23.467500,
            centerLongitude = 90.261800,
            blueprintAssetUrl = "blueprint://br-204-pier-cap-p14",
            checklistSchema = viaductChecklistSchema()
        ),
        CreateStructureRequest(
            structureCode = "TN-09",
            title = "Karnaphuli Bored Tunnel — Liner Ring #412",
            category = StructureCategory.TUNNEL,
            region = "ESTUARY-WEST",
            centerLatitude = 22.238900,
            centerLongitude = 91.812400,
            blueprintAssetUrl = "blueprint://tn-09-liner-ring-412",
            checklistSchema = tunnelChecklistSchema()
        ),
        CreateStructureRequest(
            structureCode = "BR-118",
            title = "Jamuna Box-Girder Span — Bearing Seat S07",
            category = StructureCategory.BRIDGE,
            region = "NORTH-SPAN",
            centerLatitude = 24.399700,
            centerLongitude = 89.776400,
            blueprintAssetUrl = "blueprint://br-118-bearing-seat-s07",
            checklistSchema = viaductChecklistSchema()
        )
    )

    private fun viaductChecklistSchema(): List<ChecklistFieldSchema> = listOf(
        ChecklistFieldSchema.SliderField(
            fieldId = "spalling_depth_mm",
            label = "Soffit Cover Spalling Depth",
            required = true,
            minValue = 0f,
            maxValue = 100f,
            step = 0.5f,
            unitSuffix = "mm"
        ),
        ChecklistFieldSchema.SegmentedGradeField(
            fieldId = "corrosion_grade",
            label = "AASHTO Reinforcement Corrosion Grade",
            required = true,
            options = listOf("CS1-Good", "CS2-Fair", "CS3-Poor", "CS4-Severe")
        ),
        ChecklistFieldSchema.HazardToggleField(
            fieldId = "evacuation_hazard",
            label = "Immediate Live-Load Restriction",
            required = true,
            requireCommentWhenTrue = true
        ),
        ChecklistFieldSchema.TextNoteField(
            fieldId = "field_observations",
            label = "Structural Soffit & Bearing Notes",
            required = false,
            hint = "Note flexural hairline cracking, efflorescence, or elastomeric bearing bulge"
        )
    )

    private fun tunnelChecklistSchema(): List<ChecklistFieldSchema> = listOf(
        ChecklistFieldSchema.SliderField(
            fieldId = "lining_seepage_lpm",
            label = "Segment Joint Groundwater Seepage",
            required = true,
            minValue = 0f,
            maxValue = 50f,
            step = 0.5f,
            unitSuffix = "L/min"
        ),
        ChecklistFieldSchema.SegmentedGradeField(
            fieldId = "lining_condition",
            label = "Precast Segment Ring Condition",
            required = true,
            options = listOf("CS1-Intact", "CS2-Hairline", "CS3-Leakage", "CS4-Spalled")
        ),
        ChecklistFieldSchema.HazardToggleField(
            fieldId = "evacuation_hazard",
            label = "Immediate Track Closure Required",
            required = true,
            requireCommentWhenTrue = true
        ),
        ChecklistFieldSchema.TextNoteField(
            fieldId = "field_observations",
            label = "Crown Convergence & Gasket Notes",
            required = false,
            hint = "Log segment lipping offset or EPDM gasket extrusion"
        )
    )

    companion object {
        const val SUPERVISOR_DEMO_PASSWORD = "StrataCommand#2026"
    }
}
