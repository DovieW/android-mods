package com.doview.androidmods.remotesend

import com.doview.androidmods.core.remotesend.Invite
import com.doview.androidmods.core.remotesend.canonicalId
import com.doview.androidmods.core.remotesend.remoteJson
import com.doview.androidmods.core.remotesend.unb64
import java.net.URI

private val invitationCode = Regex("[A-Za-z0-9_-]{1,8192}")
private val pairingQuery = Regex("code=([A-Za-z0-9_-]{1,8192})&transport=(tailnet|relay)")

internal fun readInvitation(code: String, relay: Boolean, now: Long = System.currentTimeMillis() / 1000): Device {
    val text = code.trim()
    require(invitationCode.matches(text)) { "Enter an invitation from Desktop Mods" }
    val invite = runCatching { remoteJson.decodeFromString<Invite>(unb64(text).decodeToString()) }
        .getOrElse { throw IllegalArgumentException("The invitation is invalid") }
    require(invite.version == 1 && invite.expires_at > now) {
        "The invitation is incompatible or has expired. Get a new invitation from Desktop Mods."
    }
    require(unb64(invite.token).size == 32 && unb64(invite.key).size == 32) { "The invitation is invalid" }
    canonicalId(invite.pair_id)
    val endpoint = runCatching { RemoteApi.endpoint(invite.url).toString() }
        .getOrElse { throw IllegalArgumentException("The invitation must use an HTTPS receiver address") }
    return Device(invite.pair_id, "", endpoint, invite.token, invite.key, relay)
}

internal fun readPairingLink(link: String): Device {
    require(link.length <= 8_300) { "The pairing link is invalid" }
    val uri = runCatching { URI(link) }.getOrNull()
    require(uri?.scheme == "dovie-android-mods" && uri.rawAuthority == "remote-send" &&
        uri.rawPath == "/pair" && uri.rawFragment == null) { "The pairing link is invalid" }
    val query = pairingQuery.matchEntire(uri.rawQuery.orEmpty())
        ?: throw IllegalArgumentException("The pairing link is invalid")
    return readInvitation(query.groupValues[1], query.groupValues[2] == "relay")
}
