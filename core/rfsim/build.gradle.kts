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

// Site-specific RF propagation, range-test ingestion and calibration. Pure Kotlin on purpose:
// no Android, no project dependencies, so the physics is testable on the JVM and reusable by
// the coverage feature, the range-test feature and the desktop app alike.
plugins {
    alias(libs.plugins.meshtastic.kmp.library)
    alias(libs.plugins.meshtastic.kotlinx.serialization)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.coroutines.core)
            api(libs.kotlinx.serialization.json)
            api(libs.okio)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.okio.fakefilesystem)
        }
        // Real-data evaluation only (src/jvmTest/.../eval): the app's ITU-R P.1812 model as a baseline, and a
        // javax.imageio WebP reader for Mapterhorn Terrarium tiles. Never on the main classpath.
        jvmTest.dependencies {
            implementation(libs.kp1812)
            implementation("com.twelvemonkeys.imageio:imageio-webp:3.12.0")
        }
    }
}
