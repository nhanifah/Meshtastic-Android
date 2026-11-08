/*
 * Copyright (c) 2026 Meshtastic LLC
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package org.meshtastic.feature.coverage

import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import org.meshtastic.core.common.ContextServices
import java.io.File

/**
 * The app's cache directory: private to the app, removed with it, and reclaimable by the system under storage pressure
 * — this is re-downloadable terrain, not user data. [CoverageTerrainBudget] caps it on top of that.
 */
internal actual fun coverageTerrainDirectory(): Path =
    File(ContextServices.app.cacheDir, COVERAGE_TERRAIN_DIR).absolutePath.toPath()

/** Earlier versions kept the cache under `filesDir`, where nothing ever reclaimed it. */
internal actual fun legacyCoverageTerrainDirectory(): Path? =
    File(ContextServices.app.filesDir, COVERAGE_TERRAIN_DIR).absolutePath.toPath()

private const val COVERAGE_TERRAIN_DIR = "terrain/coverage"

internal actual fun coverageFileSystem(): FileSystem = FileSystem.SYSTEM
