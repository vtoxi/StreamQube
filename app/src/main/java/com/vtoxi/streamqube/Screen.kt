package com.vtoxi.streamqube

import android.content.ContentResolver
import android.content.Context
import android.content.SharedPreferences
import android.view.View
import android.widget.Toast
import androidx.fragment.app.Fragment

/** A tab. The helpers keep screen code the same as in an Activity. */
abstract class Screen(layout: Int) : Fragment(layout) {
    private lateinit var app: Context
    protected val ctx: Context get() = requireContext()
    protected val applicationContext: Context get() = app
    protected val contentResolver: ContentResolver get() = app.contentResolver
    protected val packageName: String get() = app.packageName

    override fun onAttach(context: Context) {
        super.onAttach(context)
        app = context.applicationContext
    }

    protected fun <T : View> findViewById(id: Int): T = requireView().findViewById(id)
    protected fun <T> getSystemService(type: Class<T>): T = app.getSystemService(type)
    protected fun getSharedPreferences(name: String, mode: Int): SharedPreferences = app.getSharedPreferences(name, mode)
    protected fun checkSelfPermission(permission: String): Int = app.checkSelfPermission(permission)

    /** Skipped when the tab has been left in the meantime. */
    protected fun runOnUiThread(action: () -> Unit) {
        activity?.runOnUiThread { if (view != null) action() }
    }

    protected fun toast(message: String) = Toast.makeText(app, message, Toast.LENGTH_LONG).show()
}
