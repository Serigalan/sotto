// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.serigalan.kompakt.kit.InputField
import com.serigalan.kompakt.kit.MenuRow
import com.serigalan.kompakt.kit.PagedList
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.rememberPagedState

/** What the plus above the list of chats offers. */
@Composable
fun CreateScreen(onBack: () -> Unit, onContacts: () -> Unit, onUsername: () -> Unit, onNumber: () -> Unit, onGroup: () -> Unit, onLink: () -> Unit, onScan: () -> Unit) {
    Screen(stringResource(R.string.create), onBack) {
        Menu {
            page(R.string.contacts, onClick = onContacts)
            page(R.string.find_username, onClick = onUsername)
            page(R.string.find_number, onClick = onNumber)
            page(R.string.new_group, onClick = onGroup)
            page(R.string.call_link_new, onClick = onLink)
            page(R.string.scan_code, onClick = onScan)
        }
    }
}

/** Finds someone by username, such as "ada.42". */
@Composable
fun FindUsernameScreen(name: String, find: SaveUi, onName: (String) -> Unit, onBack: () -> Unit, onFind: () -> Unit) {
    Screen(stringResource(R.string.find_username), onBack, foot = { NextButton(find, name.isNotBlank(), onFind) }) {
        PagedList(rememberPagedState(), inset = false) {
            InputField(
                null, name, onName, hint = stringResource(R.string.username_hint), enabled = !find.busy, keyboardType = KeyboardType.Ascii,
                autoCorrect = false, onImeAction = onFind, autoFocus = name.isEmpty(),
            )
            find.trouble?.let { FormText(it, strong = true) }
        }
    }
}

/** Finds someone by phone number. The calling code is that of a country, unless the number is typed with one. */
@Composable
fun FindNumberScreen(number: String, country: Country, find: SaveUi, onNumber: (String) -> Unit, onBack: () -> Unit, onCountry: () -> Unit, onFind: () -> Unit) {
    Screen(stringResource(R.string.find_number), onBack, foot = { NextButton(find, number.isNotBlank(), onFind) }) {
        PagedList(rememberPagedState(), inset = false) {
            MenuRow(stringResource(R.string.country_code), onCountry, "${country.name()} (+${country.code})")
            InputField(
                null, number, onNumber, hint = stringResource(R.string.phone_number), enabled = !find.busy, keyboardType = KeyboardType.Phone,
                autoCorrect = false, onImeAction = onFind, autoFocus = number.isEmpty(),
            )
            find.trouble?.let { FormText(it, strong = true) }
        }
    }
}

@Composable
private fun NextButton(find: SaveUi, enabled: Boolean, onNext: () -> Unit) =
    PrimaryButton(stringResource(if (find.busy) R.string.searching else R.string.next), onNext, Modifier.fillMaxWidth().padding(16.dp), enabled = enabled && !find.busy)
