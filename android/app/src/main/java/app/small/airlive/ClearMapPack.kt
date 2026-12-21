package app.small.airlive

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Public
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

// 4.10 fork M on screen: D24 the offline map pack. The entry sits under Activity > Record a route's Street map switch; the
// screen ("x410:mappack") shows the pack kept on the phone, a download running, and the region list (read only on a tap).

private val PACK_INFO = InfoText(
    "The offline map pack: one region's map kept on this phone, so the map under your routes and the day's trail is drawn here, " +
        "with no signal and with no map server asked where you are.",
    "You pick a region from the Mapsforge project's list (by continent, then country or region, each with its size). Air Live " +
        "downloads that one file once, checks it is a whole map file, and then draws the map's tiles from it on this phone with " +
        "the free Mapsforge library. While the offline map is on, no map server is asked for any part of the map; outside the " +
        "region's area the map shows a plain grid. A stopped download goes on from where it stopped.",
    "Map data © OpenStreetMap contributors (ODbL), prebuilt by the Mapsforge project, from its download mirror. Drawn by Air Live.",
    "One download per region; the list and the file are the only requests. The map's data is as new as the file's date.",
)

@Composable
private fun Gap(h: Int = 12) = Spacer(Modifier.height(h.dp))

/** Activity > Record a route, right under the Street map switch: the way into the offline map pack. */
@Composable
fun MapPackRow(s: UiState) {
    val nav = LocalNav.current
    Gap(8)
    RowGroup {
        ListRow("Offline map", MapPack.rowWords(s.out.mappack, s.out.on(MapPack.ON)), Icons.Rounded.DownloadForOffline, chevron = true) {
            nav.open(X410.ROUTE + "mappack")
        }
    }
}

/** A 4.10 fork M screen ("x410:mappack..."). */
@Composable
fun MapPackScreen(id: String, s: UiState) {
    if (!id.startsWith("mappack")) { DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }; return }
    val a = LocalActs.current
    val u = s.out.mappack
    val on = s.out.on(MapPack.ON)
    val today = LocalDate.now(LocalClock.current)
    val zone = ZoneId.systemDefault()
    DetailScreen("Offline map", PACK_INFO) {
        Section("Your map pack") {
            val p = u.pack
            val job = u.job
            if (p == null && job == null) {
                EmptyBlock(if (!NetGate.on) "No map pack, and this build cannot download one: it has no Internet access." else "No map pack yet. Choose one region below: it is downloaded once, then the map is drawn on this phone with no signal and no map server.")
            }
            if (p != null) {
                RowGroup {
                    SwitchRow(
                        "Use the offline map",
                        if (on) "Routes and the day's trail are drawn from it; no map server asked" else "Off: the online map shows while Street map is on",
                        on,
                    ) { a.out(OutCmd.Switch(MapPack.ON, it)) }
                }
                Gap(8)
                ValueRows(listOf(
                    Triple("Region", regionWhere(p.path), p.name),
                    Triple("Size", "On this phone", MapPack.size(p.bytes)),
                    Triple("Map data from", "The date of the region file", Fmt.date(Instant.ofEpochMilli(p.mapDate).atZone(zone).toLocalDate(), today)),
                    Triple("Downloaded", null, Fmt.date(Instant.ofEpochMilli(p.gotAt).atZone(zone).toLocalDate(), today)),
                ))
                Gap(4)
                Note("Covers ${p.box.words()}. Outside that area the map shows a plain grid while the offline map is on.")
                Gap()
                OutlinedButton("Remove the map pack", Icons.Rounded.Delete) { a.out(OutCmd.MapPack(MapPackCmd.Remove)) }
            }
            if (job != null) {
                if (p != null) Gap(20)
                JobBlock(job, p != null)
            }
        }
        Section("Choose a region") { if (!NetGate.on) Note(NetGate.OFF_WORDS) else BrowseBlock(u) } // 4.14 Z3
        Section("Where the map comes from") {
            Note(MapPack.ATTRIBUTION + " Drawn on this phone by the free Mapsforge library. Only the region list, read when you ask for it, and the one download leave the phone.")
        }
    }
}

/** "Asia · Example land" for "asia/example-land/example-zone.map". */
private fun regionWhere(path: String): String? =
    path.split('/').dropLast(1).filter { it.isNotEmpty() }.joinToString(" · ") { MapPack.pretty(it) }.ifEmpty { null }

@Composable
private fun JobBlock(job: PackJob, hasPack: Boolean) {
    val a = LocalActs.current
    val c = air
    when {
        job.failed != null -> {
            ToneLine("Download stopped: ${job.failed}", Tone.WATCH)
            Gap(4)
            if (job.done > 0) Note("${MapPack.progress(job.done, job.total)} kept; Download goes on from there.")
            Gap(8)
            FilledButton("Download ${job.region.name} again") { a.out(OutCmd.MapPack(MapPackCmd.Download(job.region))) }
        }
        job.checking -> {
            T("Checking ${job.region.name}", AirType.bodyStrong)
            Gap(8)
            ProgressBar(1f)
            Gap(4)
            Note("The file is checked before it replaces any map pack.")
        }
        else -> {
            T("Downloading ${job.region.name}", AirType.bodyStrong)
            Gap(8)
            ProgressBar(MapPack.fraction(job.done, job.total))
            Gap(4)
            T(MapPack.progress(job.done, job.total), AirType.secondary, color = c.text2)
            Gap(4)
            Note(if (hasPack) "The map pack you have keeps working until this one is complete and checked." else "Stopping keeps what came so far; Download goes on from there.")
            Gap(8)
            OutlinedButton("Stop the download") { a.out(OutCmd.MapPack(MapPackCmd.Cancel)) }
        }
    }
}

@Composable
private fun BrowseBlock(u: MapPackUi) {
    val a = LocalActs.current
    val b = u.browse
    val busy = u.job?.let { it.failed == null } == true
    b.picked?.let { r ->
        Panel {
            T(r.name, AirType.titleM)
            regionWhere(r.path)?.let { T(it, AirType.secondary, color = air.text2) }
            Gap(8)
            val size = r.bytes?.let { MapPack.size(it) }
            if (r.bytes != null && r.bytes > MapPack.BIG) {
                ToneLine("Large file: $size. Air Live cannot tell Wi-Fi from mobile data, so check before you start.", Tone.WATCH)
                Gap(4)
            }
            u.free?.let { Note("${MapPack.size(it)} free on this phone.") }
            if (u.pack != null) Note("It replaces your map pack (${u.pack.name}) once it is complete and checked.")
            Gap(12)
            if (busy) Note("A download is running; stop it first.")
            else FilledButton(if (size != null) "Download $size" else "Download", Icons.Rounded.DownloadForOffline) { a.out(OutCmd.MapPack(MapPackCmd.Download(r))) }
            Gap(4)
            TextButton("Back to the list") { a.out(OutCmd.MapPack(MapPackCmd.Pick(null))) }
        }
        Gap()
    }
    val items = b.items
    when {
        b.loading -> Note("Reading the list of ${MapPack.crumbs(b.path).last().second.lowercase()} from the Mapsforge download mirror.")
        b.failed != null -> {
            ToneLine(b.failed.replaceFirstChar { it.uppercase() }, Tone.WATCH)
            Gap(8)
            TextButton("Try again") { a.out(OutCmd.MapPack(MapPackCmd.Browse(b.path))) }
        }
        items == null -> {
            Note("Air Live asks the Mapsforge download mirror for its list of regions only when you tap here. Each region shows its size before anything is downloaded.")
            Gap(8)
            FilledButton("Show the regions", Icons.Rounded.Public) { a.out(OutCmd.MapPack(MapPackCmd.Browse(""))) }
        }
        else -> {
            T(MapPack.crumbs(b.path).joinToString(" › ") { it.second }, AirType.secondary, color = air.text2)
            if (b.path.isNotEmpty()) TextButton("Up one level") { a.out(OutCmd.MapPack(MapPackCmd.Browse(MapPack.up(b.path)))) }
            Gap(4)
            if (items.isEmpty()) { Note("Nothing to download in this folder."); return }
            RowGroup {
                items.forEachIndexed { i, r ->
                    if (i > 0) Divider()
                    if (r.folder) ListRow(r.name, null, Icons.Rounded.Folder, chevron = true) { a.out(OutCmd.MapPack(MapPackCmd.Browse(r.path))) }
                    else ListRow(r.name, null, Icons.Rounded.Map, value = r.bytes?.let { MapPack.size(it) }) { a.out(OutCmd.MapPack(MapPackCmd.Pick(r))) }
                }
            }
        }
    }
}

