package com.halo.music.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** The app's own icon set, on a 24-unit grid. */
object Icons {
    private class Line(val path: String, val width: Float = 1.9f)

    private fun icon(name: String, fill: String? = null, vararg lines: Line): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            if (fill != null) addPath(addPathNodes(fill), fill = SolidColor(Color.Black))
            lines.forEach {
                addPath(addPathNodes(it.path), stroke = SolidColor(Color.Black), strokeLineWidth = it.width,
                    strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
            }
        }.build()

    val Home = icon("home", "M11,2.9 a1.6,1.6 0 0 1 2,0 l7.6,6.3 a1.8,1.8 0 0 1 .6,1.4 V19.4 A1.8,1.8 0 0 1 19.4,21.2 H15 V15.4 a1.2,1.2 0 0 0 -1.2,-1.2 h-3.6 A1.2,1.2 0 0 0 9,15.4 V21.2 H4.6 A1.8,1.8 0 0 1 2.8,19.4 V10.6 a1.8,1.8 0 0 1 .6,-1.4 Z")
    val New = icon("new", "M5,3 h4.2 a2,2 0 0 1 2,2 v4.2 a2,2 0 0 1 -2,2 H5 a2,2 0 0 1 -2,-2 V5 a2,2 0 0 1 2,-2 Z M14.8,3 H19 a2,2 0 0 1 2,2 v4.2 a2,2 0 0 1 -2,2 h-4.2 a2,2 0 0 1 -2,-2 V5 a2,2 0 0 1 2,-2 Z M5,12.8 h4.2 a2,2 0 0 1 2,2 V19 a2,2 0 0 1 -2,2 H5 a2,2 0 0 1 -2,-2 v-4.2 a2,2 0 0 1 2,-2 Z M14.8,12.8 H19 a2,2 0 0 1 2,2 V19 a2,2 0 0 1 -2,2 h-4.2 a2,2 0 0 1 -2,-2 v-4.2 a2,2 0 0 1 2,-2 Z")
    val Radio = icon("radio", "M12,9.9 a2.1,2.1 0 1 1 -.01,0 Z",
        Line("M8.5,8.4 a5,5 0 0 0 0,7.2 M15.5,8.4 a5,5 0 0 1 0,7.2"),
        Line("M5.4,5.6 a9,9 0 0 0 0,12.8 M18.6,5.6 a9,9 0 0 1 0,12.8"))
    val Library = icon("library", "M7,2.2 h10 a.9,.9 0 0 1 0,1.8 h-10 a.9,.9 0 0 1 0,-1.8 Z M5.6,5 h12.8 a.9,.9 0 0 1 0,1.8 H5.6 a.9,.9 0 0 1 0,-1.8 Z M5.4,7.9 h13.2 a2.4,2.4 0 0 1 2.4,2.4 v9 a2.4,2.4 0 0 1 -2.4,2.4 H5.4 A2.4,2.4 0 0 1 3,19.3 v-9 a2.4,2.4 0 0 1 2.4,-2.4 Z M15.6,10.1 l-4.9,1.1 a.7,.7 0 0 0 -.5,.7 v4.2 a2,2 0 1 0 1.2,1.8 v-4 l3.6,-.8 v2 a2,2 0 1 0 1.2,1.8 v-6.2 a.6,.6 0 0 0 -.6,-.6 Z")
    val Search = icon("search", null, Line("M10.6,4 a6.6,6.6 0 1 1 -.01,0 Z", 2.2f), Line("M15.6,15.6 L20.4,20.4", 2.6f))

    val Play = icon("play", "M7,4.6 a1.5,1.5 0 0 1 2.3,-1.3 l11.2,7.3 a1.7,1.7 0 0 1 0,2.8 L9.3,20.7 A1.5,1.5 0 0 1 7,19.4 Z")
    val Pause = icon("pause", "M6.6,4 h2.6 a1.2,1.2 0 0 1 1.2,1.2 v13.6 a1.2,1.2 0 0 1 -1.2,1.2 H6.6 a1.2,1.2 0 0 1 -1.2,-1.2 V5.2 A1.2,1.2 0 0 1 6.6,4 Z M14.8,4 h2.6 a1.2,1.2 0 0 1 1.2,1.2 v13.6 a1.2,1.2 0 0 1 -1.2,1.2 h-2.6 a1.2,1.2 0 0 1 -1.2,-1.2 V5.2 A1.2,1.2 0 0 1 14.8,4 Z")
    val Forward = icon("forward", "M2,7 a1.1,1.1 0 0 1 1.7,-1 l7.6,5.1 V7 a1.1,1.1 0 0 1 1.7,-1 l8.1,5.1 a1.1,1.1 0 0 1 0,1.8 L13,18 a1.1,1.1 0 0 1 -1.7,-1 v-4.1 L3.7,18 A1.1,1.1 0 0 1 2,17 Z")
    val Backward = icon("backward", "M22,7 a1.1,1.1 0 0 0 -1.7,-1 l-7.6,5.1 V7 a1.1,1.1 0 0 0 -1.7,-1 l-8.1,5.1 a1.1,1.1 0 0 0 0,1.8 L11,18 a1.1,1.1 0 0 0 1.7,-1 v-4.1 L20.3,18 A1.1,1.1 0 0 0 22,17 Z")
    val More = icon("more", "M12,4.2 a1.8,1.8 0 1 1 -.01,0 Z M12,10.2 a1.8,1.8 0 1 1 -.01,0 Z M12,16.2 a1.8,1.8 0 1 1 -.01,0 Z")
    val Shuffle = icon("shuffle", null, Line("M3,7 h2.6 c1.6,0 2.7,.7 3.6,2.1 l3.6,5.8 c.9,1.4 2,2.1 3.6,2.1 H20.6 M3,17 h2.6 c1.6,0 2.7,-.7 3.6,-2.1 l3.6,-5.8 C13.700,7.700 14.800,7 16.400,7 H20.600 M18.4,4.4 L21,7 L18.4,9.600 M18.400,14.400 L21,17 L18.400,19.600"))
    val Repeat = icon("repeat", null, Line("M4,11.400 V10 a3.400,3.400 0 0 1 3.400,-3.400 H20 M17.400,4 L20,6.600 L17.400,9.200 M20,12.600 V14 a3.400,3.400 0 0 1 -3.400,3.400 H4 M6.600,14.800 L4,17.400 L6.600,20"))
    val RepeatOne = icon("repeatOne", null, Line("M4,11.400 V10 a3.400,3.400 0 0 1 3.400,-3.400 H20 M17.400,4 L20,6.600 L17.400,9.200 M20,12.600 V14 a3.400,3.400 0 0 1 -3.400,3.400 H4 M6.600,14.800 L4,17.400 L6.600,20"), Line("M10.900,10.600 L12.400,9.700 V14.300", 1.7f))
    val Infinity = icon("infinity", null, Line("M12,12 C10.200,9.400 8.700,8.200 6.900,8.200 a3.800,3.800 0 0 0 0,7.600 C8.700,15.800 10.200,14.600 12,12 C13.800,9.400 15.300,8.200 17.100,8.200 a3.800,3.800 0 0 1 0,7.600 C15.300,15.800 13.800,14.600 12,12 Z"))
    /** Two songs, overlapping. */
    val Automix = icon("automix", "M12,7.600 a6,6 0 0 1 0,8.800 a6,6 0 0 1 0,-8.800 Z", Line("M8.500,6 a6,6 0 1 1 -.01,0 Z", 1.7f), Line("M15.500,6 a6,6 0 1 1 -.01,0 Z", 1.7f))
    val Lyrics = icon("lyrics", null, Line("M6.400,4 H17.600 A3.400,3.400 0 0 1 21,7.400 V13.200 A3.400,3.400 0 0 1 17.600,16.600 H12.600 L8.400,20.200 V16.600 H6.400 A3.400,3.400 0 0 1 3,13.200 V7.400 A3.400,3.400 0 0 1 6.400,4 Z"), Line("M8,8.600 H16 M8,12 H13"))
    val Queue = icon("queue", "M4,5 a1.300,1.300 0 1 1 -.01,0 Z M4,10.700 a1.300,1.300 0 1 1 -.01,0 Z M4,16.400 a1.300,1.300 0 1 1 -.01,0 Z", Line("M8.800,6.300 H20.600 M8.800,12 H20.600 M8.800,17.700 H20.600", 2f))
    val Moon = icon("moon", "M19.8,14.700 A8.300,8.300 0 0 1 9.300,4.200 A8.300,8.300 0 1 0 19.800,14.700 Z")
    val Video = icon("video", null, Line("M5.400,6 H13 a2.400,2.400 0 0 1 2.400,2.400 V15.600 A2.400,2.400 0 0 1 13,18 H5.400 A2.400,2.400 0 0 1 3,15.600 V8.400 A2.400,2.400 0 0 1 5.400,6 Z M15.600,10.600 L21,7.600 V16.400 L15.600,13.400"))
    private const val STAR = "M12,3.200 l2.700,5.500 l6,.9 l-4.350,4.250 l1.020,6 L12,17 l-5.370,2.850 l1.020,-6 L3.300,9.600 l6,-.9 Z"
    val Star = icon("star", null, Line(STAR, 1.7f))
    val StarFill = icon("starFill", STAR, Line(STAR, 1.7f))
    val Back = icon("back", null, Line("M20,12 H4.600 M11,5.400 L4.400,12 L11,18.600", 2.200f))
    val Chevron = icon("chevron", null, Line("M9,5 L16,12 L9,19", 2.200f))
    val Plus = icon("plus", null, Line("M12,4.600 V19.400 M4.600,12 H19.400", 2.200f))
    val Close = icon("close", null, Line("M6,6 L18,18 M18,6 L6,18", 2.200f))
    val Check = icon("check", null, Line("M5,12.600 L10,17.400 L19.200,7", 2.300f))
    val Person = icon("person", "M12,3.200 a4.400,4.400 0 1 1 -.01,0 Z M12,13.800 c5,0 8.400,2.600 8.400,5.600 c0,.900 -.700,1.400 -1.600,1.400 H5.200 c-.900,0 -1.600,-.500 -1.600,-1.400 c0,-3 3.400,-5.600 8.400,-5.600 Z")
    val Album = icon("album", "M12,10.200 a1.800,1.800 0 1 1 -.01,0 Z", Line("M12,3.200 a8.800,8.800 0 1 1 -.01,0 Z"), Line("M12,6.800 a5.200,5.200 0 0 1 5.200,5.200", 1.500f))
    val Note = icon("note", "M19,3.300 L9.600,5.400 a1.100,1.100 0 0 0 -.900,1.100 V15.600 a3.300,3.300 0 1 0 1.900,3 V9.600 L18.100,7.900 V13.500 a3.300,3.300 0 1 0 1.900,3 V4.100 a.800,.800 0 0 0 -1,-.8 Z")
    val Playlist = icon("playlist", "M20,4.800 l-3.900,.9 a.900,.900 0 0 0 -.7,.9 v7.700 a2.700,2.700 0 1 0 1.600,2.500 V9.300 l3.100,-.7 a.700,.700 0 0 0 .600,-.7 V5.500 a.700,.700 0 0 0 -.700,-.700 Z", Line("M4,6.400 H12 M4,11.200 H12 M4,16 H8.600"))
    val Genre = icon("genre", null, Line("M7,20 V9 M12,20 V4 M17,20 V12", 2.600f))
    val Pin = icon("pin", "M9,3 h6 a.9,.9 0 0 1 .5,1.600 L14.700,5.500 l.7,5 l2.500,2.300 a.900,.900 0 0 1 -.6,1.600 H6.700 a.900,.900 0 0 1 -.6,-1.600 l2.500,-2.300 l.7,-5 L8.500,4.600 A.9,.9 0 0 1 9,3 Z", Line("M12,14 V20.600", 1.700f))
    val Trash = icon("trash", null, Line("M4.600,6.600 H19.400 M9.400,6.400 V4.600 a1,1 0 0 1 1,-1 h3.200 a1,1 0 0 1 1,1 V6.400 M6.400,6.800 L7.200,18.800 a1.600,1.600 0 0 0 1.600,1.500 h6.400 a1.600,1.600 0 0 0 1.600,-1.500 L17.600,6.800 M10,10.600 V16.400 M14,10.600 V16.400", 1.700f))
    val PlayNext = icon("playNext", "M3.600,5 a.9,.9 0 0 1 1.400,-.8 l4.600,2.900 a.9,.9 0 0 1 0,1.500 L5,11.500 a.900,.900 0 0 1 -1.400,-.8 Z", Line("M13,7.800 H20.600 M4,14.600 H20.600 M4,19 H20.600"))
    val VolumeLow = icon("volumeLow", "M12.600,4.900 V19.100 a.9,.9 0 0 1 -1.500,.7 L7,16 H4.400 A1.400,1.400 0 0 1 3,14.600 V9.400 A1.400,1.400 0 0 1 4.400,8 H7 l4.100,-3.800 a.9,.9 0 0 1 1.500,.7 Z")
    val VolumeHigh = icon("volumeHigh", "M12.600,4.900 V19.100 a.9,.9 0 0 1 -1.500,.7 L7,16 H4.400 A1.400,1.400 0 0 1 3,14.600 V9.400 A1.400,1.400 0 0 1 4.400,8 H7 l4.100,-3.800 a.9,.9 0 0 1 1.500,.7 Z", Line("M15.600,9.200 a4,4 0 0 1 0,5.600 M18.200,6.600 a7.600,7.600 0 0 1 0,10.800", 1.700f))
}
