package id.webdev.studio.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import id.webdev.studio.github.LfsUtil
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Seperti OpenMultipleDocuments tetapi izin bacanya persisten, supaya unggahan bisa dilanjutkan setelah aplikasi ditutup. */
private class OpenMultiPersist : ActivityResultContracts.OpenMultipleDocuments() {
    override fun createIntent(context: android.content.Context, input: Array<String>): Intent =
        super.createIntent(context, input).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
}

/** Tab GitHub: unggah file & folder APA PUN (tidak harus proyek) ke repo, dengan Git LFS untuk file besar. */
@Composable
fun GitHubScreen(vm: AppViewModel) {
    val ctx = LocalContext.current
    var repoUrl by rememberSaveable { mutableStateOf("") }
    var user by rememberSaveable { mutableStateOf(vm.ghSavedUser()) }
    var token by rememberSaveable { mutableStateOf("") }
    var branch by rememberSaveable { mutableStateOf("") }
    var subdir by rememberSaveable { mutableStateOf("") }
    var message by rememberSaveable { mutableStateOf("Upload dari WebDev Studio") }
    var lfsOn by rememberSaveable { mutableStateOf(true) }
    var lfsMb by rememberSaveable { mutableStateOf("25") }
    var lfsExt by rememberSaveable { mutableStateOf("") }
    var showAdv by rememberSaveable { mutableStateOf(false) }
    val thresholdBytes = (lfsMb.toLongOrNull() ?: 25L).coerceAtLeast(1) * 1_000_000L
    val pm = ctx.getSystemService(android.content.Context.POWER_SERVICE) as PowerManager
    var batteryFree by androidx.compose.runtime.remember { mutableStateOf(Build.VERSION.SDK_INT < 23 || pm.isIgnoringBatteryOptimizations(ctx.packageName)) }
    val askNotif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    var hasToken by androidx.compose.runtime.remember { mutableStateOf(vm.ghHasToken()) }

    val pickFiles = rememberLauncherForActivityResult(OpenMultiPersist()) { vm.ghAddFiles(it) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
        if (u != null) {
            try { ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            vm.ghAddFolder(u)
        }
    }

    val busy = vm.ghBusy
    val result = vm.ghResult

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("GITHUB UPLOADER", color = Dev.Muted, fontSize = 12.sp, fontFamily = Dev.Mono, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text("Unggah file atau folder apa pun ke repo GitHub dalam satu commit. File besar lewat Git LFS.", color = Dev.Muted, fontSize = 12.sp)
        Spacer(Modifier.height(12.dp))

        val pending = vm.ghPending
        if (pending != null && busy == null) {
            Card(colors = CardDefaults.cardColors(containerColor = Dev.Surface), border = BorderStroke(1.dp, Dev.Amber)) {
                Column(Modifier.padding(12.dp)) {
                    Text("Unggahan belum selesai", color = Dev.Amber, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text("${pending.items.size} sumber → ${pending.repoUrl}. Bagian yang sudah terkirim tidak diulang " +
                        "(file besar yang terputus diulang dari awal file itu).", color = Dev.Muted, fontSize = 12.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = { vm.ghResume() }) { Icon(Icons.Filled.PlayArrow, "Lanjutkan unggahan"); Spacer(Modifier.width(6.dp)); Text("Lanjutkan") }
                        Spacer(Modifier.width(8.dp))
                        IconButton(onClick = { vm.ghDiscardPending() }) { Icon(Icons.Filled.Delete, "Buang unggahan tertunda", tint = Dev.Red) }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        if (!batteryFree) {
            Card(colors = CardDefaults.cardColors(containerColor = Dev.Surface), border = BorderStroke(1.dp, Dev.Border)) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Agar unggahan besar tidak dimatikan Android saat di latar belakang, izinkan aplikasi berjalan tanpa penghematan baterai.",
                        color = Dev.Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        try { ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))); batteryFree = true }
                        catch (_: Exception) {}
                    }) { Text("Izinkan") }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        Card(colors = CardDefaults.cardColors(containerColor = Dev.Surface), border = BorderStroke(1.dp, Dev.Border)) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Sumber (${vm.ghItems.size})", color = Dev.Text, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    IconButton(onClick = { pickFiles.launch(arrayOf("*/*")) }) { Icon(AppIcons.File, "Pilih file", tint = Dev.Blue) }
                    IconButton(onClick = { pickFolder.launch(null) }) { Icon(AppIcons.Folder, "Pilih folder", tint = Dev.Blue) }
                    IconButton(onClick = { vm.ghClearItems() }, enabled = vm.ghItems.isNotEmpty()) { Icon(Icons.Filled.Delete, "Kosongkan", tint = Dev.Red) }
                }
                if (vm.ghItems.isEmpty()) Text("Belum ada. Ketuk ikon dokumen untuk memilih file (boleh banyak) atau ikon folder untuk memilih folder.", color = Dev.Muted, fontSize = 12.sp)
                vm.ghItems.toList().forEach { s ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (s.isDir) AppIcons.Folder else AppIcons.File, null, tint = if (s.isDir) Dev.Blue else Dev.Muted, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(s.name, color = Dev.Text, fontSize = 13.sp, maxLines = 1, modifier = Modifier.weight(1f))
                        if (!s.isDir && s.size >= 0) {
                            if (s.size > 2_000_000_000L) Text("> 2 GB ✕ ", color = Dev.Red, fontSize = 11.sp, fontFamily = Dev.Mono)
                            else if (lfsOn && LfsUtil.isLfs(s.size, thresholdBytes, s.name, LfsUtil.parseExtensions(lfsExt))) Text("LFS ", color = Dev.Amber, fontSize = 11.sp, fontFamily = Dev.Mono, fontWeight = FontWeight.Bold)
                            Text(humanSize(s.size), color = Dev.Muted, fontSize = 11.sp, fontFamily = Dev.Mono)
                        }
                        IconButton(onClick = { vm.ghRemoveItem(s) }) { Icon(Icons.Filled.Close, "Hapus dari daftar", tint = Dev.Muted) }
                    }
                }
                if (vm.ghItems.any { it.isDir }) Text("Isi folder: node_modules, .git, .env*, *.pem, *.key dikecualikan. File yang dipilih satu per satu diunggah apa adanya.",
                    color = Dev.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }
        Spacer(Modifier.height(12.dp))

        OutlinedTextField(repoUrl, { repoUrl = it }, singleLine = true, label = { Text("Link repo (https://github.com/user/repo.git)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(user, { user = it.trim() }, singleLine = true, label = { Text("Username GitHub") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(token, { token = it.trim() }, singleLine = true,
            label = { Text(if (hasToken) "Token (kosong = pakai yang tersimpan)" else "Token (ghp_… / github_pat_…)") },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(branch, { branch = it.trim() }, singleLine = true, label = { Text("Branch") }, placeholder = { Text("default") }, modifier = Modifier.weight(1f))
            OutlinedTextField(subdir, { subdir = it }, singleLine = true, label = { Text("Subfolder repo") }, placeholder = { Text("(akar)") }, modifier = Modifier.weight(1f))
        }
        OutlinedTextField(message, { message = it }, label = { Text("Pesan commit") }, modifier = Modifier.fillMaxWidth())

        Spacer(Modifier.height(8.dp))
        val files = vm.ghItems.filter { !it.isDir }
        val bigFiles = files.filter { it.size >= 0 && LfsUtil.isLfs(it.size, thresholdBytes, it.name, LfsUtil.parseExtensions(lfsExt)) }
        Card(colors = CardDefaults.cardColors(containerColor = Dev.Surface), border = BorderStroke(1.dp, Dev.Border)) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (lfsOn) "Git LFS: otomatis" else "Git LFS: mati", color = Dev.Text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Text(if (lfsOn) "Tidak perlu diatur. File besar (> ${lfsMb.ifBlank { "25" }} MB) otomatis dikirim lewat Git LFS — aplikasi yang membuat pointer dan .gitattributes."
                             else "File > 25 MB akan dilewati. Nyalakan lagi agar file besar ikut terunggah.", color = Dev.Muted, fontSize = 12.sp)
                    }
                    Switch(lfsOn, { lfsOn = it })
                }
                if (lfsOn && files.isNotEmpty())
                    Text(if (bigFiles.isEmpty()) "Dari file yang dipilih: tidak ada yang perlu LFS (isi folder dicek saat unggah)."
                         else "${bigFiles.size} file akan lewat LFS (${humanSize(bigFiles.sumOf { it.size })}).",
                        color = Dev.Amber, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                if (files.any { it.size > 2_000_000_000L })
                    Text("File di atas 2 GB ditolak GitHub LFS (batas per file). Pecah dulu menjadi bagian lebih kecil (mis. zip split).", color = Dev.Red, fontSize = 12.sp)
                TextButton(onClick = { showAdv = !showAdv }) { Text(if (showAdv) "Sembunyikan pengaturan lanjutan" else "Pengaturan lanjutan", fontSize = 12.sp) }
                if (showAdv) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(lfsMb, { lfsMb = it.filter(Char::isDigit).take(5) }, singleLine = true, label = { Text("Batas MB") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
                        OutlinedTextField(lfsExt, { lfsExt = it }, singleLine = true, label = { Text("Selalu LFS (zip,mp4)") }, modifier = Modifier.weight(2f))
                    }
                    Text("Akun gratis GitHub: ±10 GiB penyimpanan LFS dan ±10 GiB bandwidth per bulan, maks 2 GiB per file. Kuota habis → unggah ditolak dengan pesan jelas.",
                        color = Dev.Muted, fontSize = 11.sp)
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        if (busy != null && result == null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp))
                Text(busy, color = Dev.Text, fontSize = 12.sp, fontFamily = Dev.Mono, modifier = Modifier.weight(1f))
            }
            TextButton(onClick = { vm.ghCancelUpload() }) { Text("Batalkan", color = Dev.Red) }
            Text("Aman ditinggal: unggahan tetap jalan di latar belakang (lihat notifikasi). Kalau sinyal putus, aplikasi menunggu lalu lanjut otomatis.",
                color = Dev.Muted, fontSize = 11.sp)
        } else {
            Button(
                modifier = Modifier.fillMaxWidth(),
                enabled = vm.ghItems.isNotEmpty() && repoUrl.isNotBlank() && (token.isNotBlank() || hasToken),
                onClick = {
                    if (Build.VERSION.SDK_INT >= 33) askNotif.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    vm.ghPushItems(repoUrl, user, token, branch, message, subdir, lfsOn, lfsMb.toIntOrNull() ?: 25, lfsExt); hasToken = true
                }
            ) { Icon(AppIcons.Upload, "Unggah ke GitHub") }
            if (hasToken) TextButton(onClick = { vm.ghForget(); hasToken = false }) { Text("Hapus token tersimpan", color = Dev.Red, fontSize = 12.sp) }
        }

        result?.let { res ->
            Spacer(Modifier.height(8.dp))
            res.fold(
                onSuccess = { r ->
                    Text(r.message, color = Dev.Green, fontSize = 13.sp)
                    if (r.skipped.isNotEmpty()) {
                        Text("Dilewati (${r.skipped.size}):", color = Dev.Amber, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                        r.skipped.take(15).forEach { Text("• $it", color = Dev.Muted, fontSize = 11.sp, fontFamily = Dev.Mono) }
                        if (r.skipped.size > 15) Text("… dan ${r.skipped.size - 15} lainnya", color = Dev.Muted, fontSize = 11.sp)
                    }
                    r.commitUrl?.let { u -> OutlinedButton(onClick = { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) { Text("Buka commit di GitHub") } }
                },
                onFailure = { Text(it.message ?: it.javaClass.simpleName, color = Dev.Red, fontSize = 13.sp) }
            )
        }
    }
}
