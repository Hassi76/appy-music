package com.halo.music.ui

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.halo.music.R

/** The icons the launcher can show. Each is an alias of the one activity; exactly one is on. */
enum class AppIcon(val title: String, val background: Int, val foreground: Int) {
    OIL("Oil Lens", R.drawable.icon_oil_bg, R.drawable.icon_oil_fg),
    OILCALM("Still Oil", R.drawable.icon_oilcalm_bg, R.drawable.icon_oilcalm_fg),
    /** The two above, a little smaller, for launchers with round icons. */
    OILSMALL("Oil Small", R.drawable.icon_oil_bg, R.drawable.icon_oilsmall_fg),
    OILCALMSMALL("Still Small", R.drawable.icon_oilcalm_bg, R.drawable.icon_oilcalmsmall_fg),
    CLASSIC("Inverted", R.drawable.icon_classic_bg, R.drawable.icon_classic_fg),
    RED("Red", R.drawable.icon_red_bg, R.drawable.icon_red_fg),
    MIDNIGHT("Midnight", R.drawable.icon_midnight_bg, R.drawable.icon_midnight_fg),
    GOLD("Gold", R.drawable.icon_gold_bg, R.drawable.icon_gold_fg),
    PRISM("Prism", R.drawable.icon_prism_bg, R.drawable.icon_prism_fg),
    OCEAN("Ocean", R.drawable.icon_ocean_bg, R.drawable.icon_ocean_fg),
    LIME("Lime", R.drawable.icon_lime_bg, R.drawable.icon_lime_fg),
    GLASS("Glass", R.drawable.icon_glass_bg, R.drawable.icon_glass_fg),
    SMOKE("Smoked Glass", R.drawable.icon_smoke_bg, R.drawable.icon_smoke_fg),
    MONO("Mono", R.drawable.icon_mono_bg, R.drawable.icon_mono_fg);

    private fun component(context: Context) =
        ComponentName(context, "com.halo.music.Icon" + name.lowercase().replaceFirstChar(Char::uppercase))

    companion object {
        /** The one the listener chose; the manifest's own default only when they never have. */
        fun current(context: Context): AppIcon = entries.firstOrNull {
            context.packageManager.getComponentEnabledSetting(it.component(context)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } ?: OIL

        /** An update can bring a new default beside an older choice, which would show two icons. */
        fun tidy(context: Context) {
            val chosen = current(context)
            val stray = chosen != OIL && context.packageManager.getComponentEnabledSetting(OIL.component(context)) == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            if (stray) use(context, chosen)
        }

        /** The new one goes on before the old one goes off, so the launcher never sees none. */
        fun use(context: Context, icon: AppIcon) = (listOf(icon) + (entries - icon)).forEach {
            context.packageManager.setComponentEnabledSetting(
                it.component(context),
                if (it == icon) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
        }
    }
}
