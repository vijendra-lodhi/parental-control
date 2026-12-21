package com.pocketnas

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** The server has one shared login. Profile fields never change credentials. */
object Profile {
    const val VERSION = "profile_version"
    private const val NAME = "profile_name"
    private const val PHOTO = "profile_photo"

    fun name(p: SharedPreferences) = p.getString(NAME, null)
        ?: p.getString(MainActivity.KEY_USERNAME, "vijendra").orEmpty()
    fun photo(p: SharedPreferences) = p.getString(PHOTO, "").orEmpty()
    fun version(p: SharedPreferences) = p.getLong(VERSION, 0)

    fun reset(p: SharedPreferences, edit: SharedPreferences.Editor) {
        edit.remove(NAME).remove(PHOTO).putLong(VERSION, version(p) + 1)
    }

    @Synchronized fun snapshot(p: SharedPreferences): JSONObject = JSONObject()
        .put("displayName", name(p)).put("photo", photo(p)).put("version", version(p))

    @Synchronized fun update(p: SharedPreferences, patch: JSONObject): JSONObject {
        require(patch.has("displayName") || patch.has("photo"))
        val edit = p.edit()
        if (patch.has("displayName")) {
            val name = (patch.get("displayName") as String).trim()
            require(name.length in 1..64 && name.none { it.isISOControl() })
            edit.putString(NAME, name)
        }
        if (patch.has("photo")) {
            val value = patch.get("photo") as String
            edit.putString(PHOTO, if (value.isEmpty()) "" else encode(decode(value)))
        }
        edit.putLong(VERSION, version(p) + 1).apply()
        return snapshot(p)
    }

    fun encode(bitmap: Bitmap): String {
        val bytes = ByteArrayOutputStream()
        require(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, bytes))
        return Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
    }

    fun decode(value: String): Bitmap {
        val bytes = Base64.decode(value, Base64.DEFAULT)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outMimeType == "image/jpeg" && bounds.outWidth in 1..320 && bounds.outHeight in 1..320)
        return requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
    }
}
