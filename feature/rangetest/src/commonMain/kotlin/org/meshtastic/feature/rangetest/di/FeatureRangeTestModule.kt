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
package org.meshtastic.feature.rangetest.di

import io.ktor.client.HttpClient
import org.koin.core.annotation.ComponentScan
import org.koin.core.annotation.Module
import org.koin.core.annotation.Single
import org.meshtastic.core.common.util.nowMillis
import org.meshtastic.core.database.dao.RangeTestDao
import org.meshtastic.core.di.CoroutineDispatchers
import org.meshtastic.feature.rangetest.importer.RangeTestImportRepository
import org.meshtastic.feature.rangetest.importer.rangeTestImportDirectory
import org.meshtastic.feature.rangetest.importer.rangeTestImportFileSystem
import org.meshtastic.feature.rangetest.prediction.PredictionOsm
import org.meshtastic.feature.rangetest.prediction.PredictionTerrain
import org.meshtastic.feature.rangetest.survey.SiteSurveySpotStore

@Module
@ComponentScan("org.meshtastic.feature.rangetest")
class FeatureRangeTestModule {
    /** The import store lives in app-private storage; see `rangeTestImportDirectory`. */
    @Single
    fun provideRangeTestImportRepository(
        dao: RangeTestDao,
        dispatchers: CoroutineDispatchers,
    ): RangeTestImportRepository = RangeTestImportRepository(
        rangeTestImportFileSystem(),
        rangeTestImportDirectory(),
        dao,
        { nowMillis },
        dispatchers.io,
    )

    /** Prediction terrain tiles sit next to the imports, in the same app-private storage. */
    @Single
    fun providePredictionTerrain(dispatchers: CoroutineDispatchers): PredictionTerrain {
        val imports = rangeTestImportDirectory()
        val dir = (imports.parent ?: imports) / PREDICTION_TERRAIN_DIR
        return PredictionTerrain(PredictionTerrain.store(rangeTestImportFileSystem(), dir), dispatchers.io)
    }

    /** OSM responses are cached next to the terrain, in the same app-private storage. */
    @Single
    fun providePredictionOsm(http: HttpClient, dispatchers: CoroutineDispatchers): PredictionOsm {
        val imports = rangeTestImportDirectory()
        val dir = (imports.parent ?: imports) / PREDICTION_OSM_DIR
        return PredictionOsm(http, PredictionOsm.cache(rangeTestImportFileSystem(), dir), dispatchers.io) { nowMillis }
    }

    /** Site survey spots sit next to the imports, in the same app-private storage. */
    @Single
    fun provideSiteSurveySpotStore(dispatchers: CoroutineDispatchers): SiteSurveySpotStore {
        val imports = rangeTestImportDirectory()
        val file = (imports.parent ?: imports) / SITE_SURVEY_DIR / SITE_SURVEY_SPOTS_FILE
        return SiteSurveySpotStore(rangeTestImportFileSystem(), file, dispatchers.io)
    }

    private companion object {
        const val SITE_SURVEY_DIR = "survey"
        const val SITE_SURVEY_SPOTS_FILE = "spots.json"
        const val PREDICTION_TERRAIN_DIR = "terrain"
        const val PREDICTION_OSM_DIR = "osm"
    }
}
