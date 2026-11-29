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
package org.meshtastic.feature.rangetest.importer

import okio.FileSystem
import okio.Path

/**
 * Root of the imported range-test store: app-private storage (Android `filesDir`, desktop `~/.meshtastic`, iOS
 * Documents), so imported files and their measurements stay private to the app and are removed with it.
 */
internal expect fun rangeTestImportDirectory(): Path

internal expect fun rangeTestImportFileSystem(): FileSystem

internal const val RANGE_TEST_IMPORT_DIR = "rangetest/imports"
