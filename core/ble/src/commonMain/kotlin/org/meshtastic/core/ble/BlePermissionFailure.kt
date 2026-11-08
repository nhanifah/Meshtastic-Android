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
package org.meshtastic.core.ble

private const val MAX_CAUSE_DEPTH = 8

/**
 * True when this throwable, or any cause in its chain, is the platform refusing a Bluetooth operation for lack of a
 * permission (Android throws `SecurityException` once BLUETOOTH_CONNECT is revoked).
 *
 * Retrying such a failure cannot succeed until the user grants the permission again, so the transport treats it as
 * permanent and surfaces it instead of backing off forever.
 */
fun Throwable.isBlePermissionFailure(): Boolean =
    generateSequence(this) { it.cause }.take(MAX_CAUSE_DEPTH).any { it.isPlatformSecurityException() }

/** Platform check for the permission/security exception type. */
internal expect fun Throwable.isPlatformSecurityException(): Boolean
