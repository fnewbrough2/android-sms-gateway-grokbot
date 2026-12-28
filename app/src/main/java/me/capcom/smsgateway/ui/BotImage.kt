package me.capcom.smsgateway.ui

import android.graphics.Bitmap
import android.widget.ImageView
import me.capcom.smsgateway.modules.avatars.InitialsDrawable

/** @param seed the id of the bot, or its name when it is not known any more */
fun ImageView.showBot(picture: Bitmap?, name: String, seed: String) {
    if (picture != null) setImageBitmap(picture) else setImageDrawable(InitialsDrawable(name, seed))
}
