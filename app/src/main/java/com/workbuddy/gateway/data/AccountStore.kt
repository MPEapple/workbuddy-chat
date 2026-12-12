package com.workbuddy.gateway.data

import android.content.Context
import com.tencent.mmkv.MMKV
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json

/** 账号池，MMKV 落盘。所有方法都可从任意线程同步调用。 */
class AccountStore(context: Context) {

    private val kv: MMKV = MMKV.mmkvWithID(ID, MMKV.SINGLE_PROCESS_MODE) ?: MMKV.defaultMMKV()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _accounts = MutableStateFlow(read())

    val accounts: StateFlow<List<Account>> = _accounts.asStateFlow()

    private fun read(): List<Account> {
        val raw = kv.decodeString(KEY, null) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            json.decodeFromString(AccountBundle.serializer(), raw).accounts
        }.getOrDefault(emptyList())
    }

    fun snapshot(): List<Account> = _accounts.value

    fun upsert(account: Account) {
        val list = _accounts.value.toMutableList()
        val index = list.indexOfFirst { it.uid == account.uid }
        if (index >= 0) list[index] = account else list.add(0, account)
        write(list)
    }

    fun update(uid: String, block: (Account) -> Account) {
        val list = _accounts.value.toMutableList()
        val index = list.indexOfFirst { it.uid == uid }
        if (index < 0) return
        list[index] = block(list[index])
        write(list)
    }

    fun remove(uid: String) {
        write(_accounts.value.filterNot { it.uid == uid })
    }

    fun setAll(list: List<Account>) = write(list)

    private fun write(list: List<Account>) {
        _accounts.value = list
        kv.encode(KEY, json.encodeToString(AccountBundle.serializer(), AccountBundle(list)))
    }

    private companion object {
        const val ID = "workbuddy_accounts"
        const val KEY = "accounts"
    }
}
