package com.onemoresecret.remote

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import com.onemoresecret.PinField
import com.onemoresecret.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteActionsScreen(onBack: () -> Unit) {
    Scaffold(topBar = {
        TopAppBar(title = { Text("Remote execution") }, navigationIcon = { TextButton(onClick = onBack) { Text("Back") } })
    }) { padding -> Box(Modifier.padding(padding)) { RemoteActionsContent() } }
}

/** Enrollment credentials stay in memory until placed in a protected binding. */
@Composable
fun RemoteActionsContent(pending: RemoteCredential? = null, onEnrolled: () -> Unit = {}) {
    val activity = LocalActivity.current as? FragmentActivity ?: return
    val repository = remember { RemoteActionRepository(activity) }
    var bindings by remember { mutableStateOf(repository.bindings()) }
    var editing by remember { mutableStateOf<RemoteBinding?>(null) }
    var creating by remember { mutableStateOf(pending != null) }
    var credentials by remember { mutableStateOf(pending?.let { listOf(it) } ?: emptyList()) }
    var name by remember { mutableStateOf(pending?.name ?: "") }
    var kind by remember { mutableStateOf(BindingKind.ACTION_PIN) }
    var fingerprint by remember { mutableStateOf(false) }
    var pin by remember { mutableStateOf("") }
    var repeatPin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var delete by remember { mutableStateOf<RemoteBinding?>(null) }
    val results by RemoteTriggerDispatcher.results.collectAsState()
    fun edit(binding: RemoteBinding) {
        repository.open(activity, binding, { error = it }) { existing ->
            editing = binding; creating = true; name = binding.name; kind = binding.kind
            fingerprint = binding.fingerprint; pin = ""; repeatPin = ""
            credentials = (existing + listOfNotNull(pending)).distinctBy { it.id }; error = ""
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.remote_execution_keypad_help))
        if (pending != null) {
            Text("Enroll ${pending.name} on ${pending.machine}", style = MaterialTheme.typography.titleMedium)
            Text("Destination: ${pending.receiver.take(16)}…\nScript identity: ${pending.digest.take(16)}…")
            Text("Create a binding below, or add this action to an existing binding.")
        } else {
            Text("Scan a companion's enrollment QR to add an action. One binding can trigger several computers.")
        }
        for (binding in bindings) {
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(binding.name, style = MaterialTheme.typography.titleMedium)
                    Text("${kindLabel(binding.kind)} · ${if (binding.fingerprint) "PIN + fingerprint" else "PIN"} · ${if (binding.enabled) "enabled" else "disabled"}")
                    binding.actions.forEach { Text("${it.name} on ${it.machine}") }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { edit(binding) }) { Text(if (pending == null) "Edit" else "Add action here") }
                        TextButton(onClick = {
                            try { repository.setEnabled(binding, !binding.enabled); bindings = repository.bindings() }
                            catch (ex: Exception) { error = ex.message ?: "Could not save" }
                        }) { Text(if (binding.enabled) "Disable" else "Enable") }
                        TextButton(onClick = { delete = binding }) { Text("Delete") }
                    }
                }
            }
        }
        if (creating) {
            HorizontalDivider()
            Text(if (editing == null) "New binding" else "Edit binding", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(name, { name = it }, label = { Text("Binding name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (editing == null) for (candidate in BindingKind.entries) {
                Row { RadioButton(selected = kind == candidate, onClick = { kind = candidate; if (candidate == BindingKind.PANIC) fingerprint = false }); Text(kindLabel(candidate), Modifier.padding(top = 12.dp)) }
            }
            if (kind == BindingKind.ACTION_PIN) {
                Text("This PIN triggers execution without changing the workspace lock state.")
                PinField(pin, { pin = it }, if (editing == null) "Action PIN" else "New PIN (blank to keep)", Modifier.fillMaxWidth())
                PinField(repeatPin, { repeatPin = it }, "Repeat PIN", Modifier.fillMaxWidth())
            }
            if (kind == BindingKind.PANIC) Text("Runs for every panic procedure. No additional fingerprint authentication.")
            else Row {
                Checkbox(fingerprint, { fingerprint = it })
                Text("Require PIN + fingerprint", Modifier.padding(top = 12.dp))
            }
            credentials.forEach { credential ->
                Row(Modifier.fillMaxWidth()) {
                    Text("${credential.name} on ${credential.machine}", Modifier.weight(1f).padding(top = 12.dp))
                    TextButton(onClick = { credentials = credentials.filterNot { it.id == credential.id } }) { Text("Remove") }
                }
            }
            Row {
                Button(onClick = {
                    try {
                        require(pin == repeatPin) { "PINs do not match" }
                        repository.save(name, kind, fingerprint, pin, credentials, editing)
                        bindings = repository.bindings(); editing = null; creating = false; credentials = emptyList(); pin = ""; repeatPin = ""; error = ""
                        if (pending != null) onEnrolled()
                    } catch (ex: Exception) { error = ex.message ?: "Could not save binding" }
                }) { Text("Save binding") }
                if (pending == null) TextButton(onClick = { creating = false; editing = null; credentials = emptyList(); pin = ""; repeatPin = "" }) { Text("Cancel") }
            }
        }
        if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
        if (results.isNotEmpty()) {
            HorizontalDivider(); Text("Recent deliveries", style = MaterialTheme.typography.titleMedium)
            results.values.toList().asReversed().forEach { result ->
                key(result.execution) { RemoteResultCard(result) }
            }
        }
        Text("Delivery requires a running companion and an awake computer. Repeated PIN entries create new execution authorizations.")
    }
    delete?.let { b ->
        AlertDialog(onDismissRequest = { delete = null }, title = { Text("Delete binding?") },
            text = { Text("Remove ${b.name} and its stored trigger credentials? Disarm the action on the companion to revoke other enrollments too.") },
            confirmButton = { TextButton(onClick = {
                try { repository.delete(b); bindings = repository.bindings(); if (editing?.id == b.id) { editing = null; creating = false; credentials = emptyList() } }
                catch (ex: Exception) { error = ex.message ?: "Could not delete" }; delete = null
            }) { Text("Delete") } }, dismissButton = { TextButton(onClick = { delete = null }) { Text("Cancel") } })
    }
}

private fun kindLabel(kind: BindingKind) = when (kind) {
    BindingKind.ACTION_PIN -> "Action PIN"
    BindingKind.NORMAL_UNLOCK -> "Normal unlock PIN"
    BindingKind.PANIC -> "Panic procedure"
}
