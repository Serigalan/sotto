// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.device

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.accessibility.AccessibilityManager

/** The names of the apps that get to see the volume keys before Sotto does, and may keep them for themselves. */
fun Context.keyCatchers(): List<String> = getSystemService(AccessibilityManager::class.java).getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
    .filter { it.flags and AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS != 0 && it.resolveInfo.serviceInfo.packageName != packageName }
    .map { it.resolveInfo.loadLabel(packageManager).toString() }.distinct()
