# Complete source index of interactive controls — final snapshot

This is a static source index after the audit repairs, not proof of physical clicks, UI screenshots or real FCM. Every source-declared button has a listener; native fields and the intentional lock overlay are called out separately. Exact API outcomes are supported only by the tests listed in final-verification.md.

## XML controls

| ID | Type / style | Initial enabled | Initial visibility | Listener lines in MainActivity |
|---|---|---|---|---|
| `btnChooseAuthPhoto` | Button / `@style/XLinkActionButton` | true | visible | 505 |
| `authPasswordInput` | EditText / `` | true | visible | 511 |
| `btnLoginWithPassword` | Button / `@style/XLinkActionButton.Primary` | false | visible | 508 |
| `btnMenu` | Button / `@style/XLinkIconButton` | true | visible | 1366 |
| `chatListSearchInput` | EditText / `` | true | visible | 1391 |
| `btnRetryIdentity` | Button / `` | true | gone | 1360 |
| `btnBackFromAddContact` | Button / `@style/XLinkIconButton` | true | visible | 1363 |
| `addContactIdInput` | EditText / `` | true | visible | parent / native field / modal surface |
| `addContactNameInput` | EditText / `` | true | visible | parent / native field / modal surface |
| `btnAddContact` | Button / `@style/XLinkActionButton.Primary` | true | visible | 1463 |
| `btnBack` | Button / `@style/XLinkIconButton` | true | visible | 1362 |
| `chatTitle` | TextView / `` | true | visible | 1403 |
| `btnBannerAddContact` | Button / `@style/XLinkActionButton` | true | gone | 1462 |
| `btnSearch` | Button / `@style/XLinkIconButton` | true | visible | 1470 |
| `btnCall` | ImageButton / `` | true | visible | 1411 |
| `btnAccept` | Button / `@style/XLinkActionButton.Positive` | true | visible | 1414 |
| `btnDisconnect` | Button / `@style/XLinkActionButton.Danger` | true | visible | 1424 |
| `chatSearchInput` | EditText / `` | true | visible | 1486 |
| `btnClearSearch` | Button / `@style/XLinkIconButton` | true | visible | 1481 |
| `btnCancelReply` | Button / `@style/XLinkIconButton` | true | visible | 1440 |
| `btnAttachPhoto` | Button / `@style/XLinkIconButton` | true | visible | 1441 |
| `messageInput` | EditText / `` | true | visible | 1361 |
| `btnSend` | Button / `@style/XLinkIconButton` | true | visible | 1439 |
| `btnDeclineIncoming` | Button / `@style/XLinkActionButton.Danger` | true | visible | 1420 |
| `btnAcceptIncoming` | Button / `@style/XLinkActionButton.Positive` | true | visible | 1417 |
| `btnCancelOutgoingCall` | Button / `@style/XLinkActionButton.Danger` | true | visible | 1423 |
| `btnMuteMic` | Button / `@style/XLinkActionButton` | true | visible | 1426 |
| `btnToggleSpeaker` | Button / `@style/XLinkActionButton` | true | visible | 1433 |
| `btnEndActiveCall` | Button / `@style/XLinkActionButton.Danger` | true | visible | 1425 |
| `lockScreen` | LinearLayout / `` | true | gone | parent / native field / modal surface |
| `pinInput` | EditText / `` | true | visible | 509 |
| `btnUnlock` | Button / `@style/XLinkActionButton.Primary` | true | visible | 509 |
| `btnUseBiometric` | Button / `@style/XLinkActionButton` | true | gone | 510 |
| `btnDrawerClose` | Button / `@style/XLinkIconButton` | true | visible | 1367 |
| `btnCopyMyId` | ImageButton / `` | true | visible | 1368 |
| `btnDrawerShowQr` | LinearLayout / `@style/DrawerItem` | true | visible | 1372 |
| `btnDrawerScanQr` | LinearLayout / `@style/DrawerItem` | true | visible | 1376 |
| `btnNewGroup` | LinearLayout / `@style/DrawerItem` | true | visible | 1386 |
| `btnExportBackup` | LinearLayout / `@style/DrawerItem` | true | visible | 1464 |
| `btnImportBackup` | LinearLayout / `@style/DrawerItem` | true | visible | 1465 |
| `btnCheckUpdates` | LinearLayout / `@style/DrawerItem` | true | visible | 1502 |
| `btnCheckBeta` | LinearLayout / `@style/DrawerItem` | true | visible | 1506 |
| `btnShareBetaLog` | LinearLayout / `@style/DrawerItem` | true | visible | 1510 |
| `btnAppLock` | LinearLayout / `@style/DrawerItem` | true | visible | 1496 |
| `btnAppLockText` | TextView / `@style/DrawerItemText` | true | visible | parent / native field / modal surface |
| `btnLogout` | LinearLayout / `@style/DrawerItem` | true | visible | 1514 |

## Dynamic event handlers, dialogs and activity results

| Line | Owning function / initializer | Registration / gesture |
|---|---|---|
| 303 | `photoAuthPicker initializer` | `private val photoAuthPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->` |
| 346 | `photoPickerLauncher initializer` | `private val photoPickerLauncher = registerForActivityResult(` |
| 384 | `qrScanLauncher initializer` | `private val qrScanLauncher = registerForActivityResult(ScanContract()) { result ->` |
| 398 | `backupFileLauncher initializer` | `private val backupFileLauncher = registerForActivityResult(` |
| 410 | `restoreFileLauncher initializer` | `private val restoreFileLauncher = registerForActivityResult(` |
| 419 | `backupRestorePhotoLauncher initializer` | `private val backupRestorePhotoLauncher = registerForActivityResult(` |
| 453 | `onCreate` | `onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {` |
| 490 | `showSecurePrefsUnavailable` | `.setPositiveButton("Retry", null)` |
| 491 | `showSecurePrefsUnavailable` | `.setNegativeButton("Close") { _, _ -> finish() }` |
| 495 | `showSecurePrefsUnavailable` | `dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {` |
| 505 | `initializeAfterSecurePrefs` | `binding.btnChooseAuthPhoto.setOnClickListener {` |
| 508 | `initializeAfterSecurePrefs` | `binding.btnLoginWithPassword.setOnClickListener { loginWithPhotoAndPassword() }` |
| 509 | `initializeAfterSecurePrefs` | `binding.btnUnlock.setOnClickListener { attemptPinUnlock(binding.pinInput.text.toString()) }` |
| 510 | `initializeAfterSecurePrefs` | `binding.btnUseBiometric.setOnClickListener { showBiometricPrompt() }` |
| 511 | `initializeAfterSecurePrefs` | `binding.authPasswordInput.addTextChangedListener(object : android.text.TextWatcher {` |
| 579 | `continueWithLocalIdentity` | `.setPositiveButton(R.string.retry_identity) { _, _ -> continueWithLocalIdentity(id) }` |
| 580 | `continueWithLocalIdentity` | `.setNegativeButton(android.R.string.cancel) { _, _ -> finish() }` |
| 1343 | `showMyQrCode` | `.setPositiveButton("Close", null)` |
| 1360 | `bindUI` | `binding.btnRetryIdentity.setOnClickListener { retryIdentityConnection() }` |
| 1361 | `bindUI` | `binding.messageInput.doAfterTextChanged { renderComposer() }` |
| 1362 | `bindUI` | `binding.btnBack.setOnClickListener { showContactList() }` |
| 1363 | `bindUI` | `binding.btnBackFromAddContact.setOnClickListener { showContactList() }` |
| 1366 | `bindUI` | `binding.btnMenu.setOnClickListener { binding.drawerLayout.openDrawer(GravityCompat.START) }` |
| 1367 | `bindUI` | `binding.btnDrawerClose.setOnClickListener { binding.drawerLayout.closeDrawer(GravityCompat.START) }` |
| 1368 | `bindUI` | `binding.btnCopyMyId.setOnClickListener {` |
| 1372 | `bindUI` | `binding.btnDrawerShowQr.setOnClickListener {` |
| 1376 | `bindUI` | `binding.btnDrawerScanQr.setOnClickListener {` |
| 1386 | `bindUI` | `binding.btnNewGroup.setOnClickListener {` |
| 1391 | `bindUI` | `binding.chatListSearchInput.addTextChangedListener(object : android.text.TextWatcher {` |
| 1403 | `bindUI` | `binding.chatTitle.setOnClickListener {` |
| 1411 | `bindUI` | `binding.btnCall.setOnClickListener {` |
| 1414 | `bindUI` | `binding.btnAccept.setOnClickListener {` |
| 1417 | `bindUI` | `binding.btnAcceptIncoming.setOnClickListener {` |
| 1420 | `bindUI` | `binding.btnDeclineIncoming.setOnClickListener {` |
| 1423 | `bindUI` | `binding.btnCancelOutgoingCall.setOnClickListener { disconnectCall() }` |
| 1424 | `bindUI` | `binding.btnDisconnect.setOnClickListener { disconnectCall() }` |
| 1425 | `bindUI` | `binding.btnEndActiveCall.setOnClickListener { disconnectCall() }` |
| 1426 | `bindUI` | `binding.btnMuteMic.setOnClickListener {` |
| 1433 | `bindUI` | `binding.btnToggleSpeaker.setOnClickListener {` |
| 1439 | `bindUI` | `binding.btnSend.setOnClickListener { sendMessage() }` |
| 1440 | `bindUI` | `binding.btnCancelReply.setOnClickListener { cancelReply() }` |
| 1441 | `bindUI` | `binding.btnAttachPhoto.setOnClickListener {` |
| 1462 | `bindUI` | `binding.btnBannerAddContact.setOnClickListener { showAddContactFromBannerDialog(remoteId) }` |
| 1463 | `bindUI` | `binding.btnAddContact.setOnClickListener { saveCurrentContact(openAfterSave = true) }` |
| 1464 | `bindUI` | `binding.btnExportBackup.setOnClickListener { exportBackupWithCurrentAccountKey() }` |
| 1465 | `bindUI` | `binding.btnImportBackup.setOnClickListener {` |
| 1470 | `bindUI` | `binding.btnSearch.setOnClickListener {` |
| 1481 | `bindUI` | `binding.btnClearSearch.setOnClickListener {` |
| 1486 | `bindUI` | `binding.chatSearchInput.addTextChangedListener(object : android.text.TextWatcher {` |
| 1496 | `bindUI` | `binding.btnAppLock.setOnClickListener {` |
| 1502 | `bindUI` | `binding.btnCheckUpdates.setOnClickListener {` |
| 1506 | `bindUI` | `binding.btnCheckBeta.setOnClickListener {` |
| 1510 | `bindUI` | `binding.btnShareBetaLog.setOnClickListener {` |
| 1514 | `bindUI` | `binding.btnLogout.setOnClickListener {` |
| 1519 | `bindUI` | `.setPositiveButton("Log out") { _, _ -> doLogout() }` |
| 1520 | `bindUI` | `.setNegativeButton("Cancel", null)` |
| 1558 | `showAddContactFromBannerDialog` | `.setPositiveButton("Save") { _, _ ->` |
| 1569 | `showAddContactFromBannerDialog` | `.setNegativeButton("Cancel", null)` |
| 2001 | `addAddNewContactRow` | `setOnClickListener { showAddContactFromBannerDialog(id) }` |
| 2199 | `renderContacts` | `setOnClickListener { openChat(id) }` |
| 2200 | `renderContacts` | `setOnLongClickListener { showContactContextMenu(id); true }` |
| 4433 | `showNewGroupDialog` | `.setPositiveButton("Create", null)` |
| 4434 | `showNewGroupDialog` | `.setNegativeButton("Cancel", null)` |
| 4436 | `showNewGroupDialog` | `dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {` |
| 4675 | `showGroupInfo` | `builder.setPositiveButton("Manage") { _, _ -> showGroupManageDialog(groupId) }` |
| 4677 | `showGroupInfo` | `builder.setNeutralButton(if (isAdmin) "Delete group" else "Leave group") { _, _ ->` |
| 4680 | `showGroupInfo` | `.setPositiveButton(if (isAdmin) "Delete" else "Leave") { _, _ -> leaveGroup(groupId) }` |
| 4681 | `showGroupInfo` | `.setNegativeButton("Cancel", null)` |
| 4684 | `showGroupInfo` | `builder.setNegativeButton("Close", null)` |
| 4721 | `showGroupManageDialog` | `.setPositiveButton("Save", null)` |
| 4722 | `showGroupManageDialog` | `.setNegativeButton("Cancel", null)` |
| 4724 | `showGroupManageDialog` | `dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {` |
| 4965 | `createTextBubble` | `setOnLongClickListener { onLongClick(); true }` |
| 5016 | `createPhotoBubble` | `setOnClickListener { showFullScreenPhoto(path) }` |
| 5060 | `createPhotoBubble` | `setOnLongClickListener { onLongClick(); true }` |
| 5126 | `showContactContextMenu` | `.setItems(arrayOf("Edit name", "Delete contact")) { _, which ->` |
| 5148 | `showRenameContactDialog` | `.setPositiveButton("Save") { _, _ ->` |
| 5156 | `showRenameContactDialog` | `.setNegativeButton("Cancel", null)` |
| 5169 | `showDeleteContactDialog` | `.setPositiveButton("Delete") { _, _ -> deleteContact(id) }` |
| 5170 | `showDeleteContactDialog` | `.setNegativeButton("Cancel", null)` |
| 5203 | `showMessageContextMenu` | `.setItems(items.toTypedArray()) { _, which ->` |
| 5216 | `showMessageContextMenu` | `.setPositiveButton("Delete") { _, _ -> deleteMessageAt(chatId, lineTs) }` |
| 5217 | `showMessageContextMenu` | `.setNegativeButton("Cancel", null)` |
| 5427 | `showAppLockSettings` | `.setItems(items) { _, which ->` |
| 5481 | `showSetPinDialog` | `.setPositiveButton("Set") { _, _ ->` |
| 5510 | `showSetPinDialog` | `.setNegativeButton("Cancel", null)` |
| 5554 | `promptRestoreCredential` | `.setItems(arrayOf("Current account", "Backup password", "Legacy login photo")) { _, which ->` |
| 5564 | `promptRestoreCredential` | `.setNegativeButton("Cancel") { _, _ -> pendingRestoreUri = null }` |
| 5605 | `promptRestorePasswordAndImport` | `.setPositiveButton("Restore") { _, _ ->` |
| 5617 | `promptRestorePasswordAndImport` | `.setNegativeButton("Cancel") { _, _ -> pendingRestoreUri = null }` |
| 5630 | `promptBackupPasswordAndExport` | `.setPositiveButton("Export") { _, _ ->` |
| 5644 | `promptBackupPasswordAndExport` | `.setNegativeButton("Cancel", null)` |
| 5942 | `awaitUpdatePrompt` | `.setPositiveButton("Download & Install") { _, _ -> finish(UpdatePromptChoice.DOWNLOAD) }` |
| 5943 | `awaitUpdatePrompt` | `.setNegativeButton("Later") { _, _ -> finish(UpdatePromptChoice.CANCEL) }` |
| 5944 | `awaitUpdatePrompt` | `.setOnCancelListener { finish(UpdatePromptChoice.CANCEL) }` |
| 5946 | `awaitUpdatePrompt` | `dialog.setOnDismissListener { finish(UpdatePromptChoice.CANCEL) }` |
| 5967 | `awaitInstallPermission` | `.setPositiveButton("Open settings") { _, _ ->` |
| 5973 | `awaitInstallPermission` | `.setNegativeButton("Cancel") { _, _ -> finish(false) }` |
| 5974 | `awaitInstallPermission` | `.setOnCancelListener { finish(false) }` |
| 5976 | `awaitInstallPermission` | `dialog.setOnDismissListener { finish(false) }` |
| 5994 | `showUpdateProgress` | `.setNegativeButton("Cancel", null)` |
| 6734 | `acceptIncomingPhotoTransfer` | `.setPositiveButton("Accept") { _, _ ->` |
| 6739 | `acceptIncomingPhotoTransfer` | `.setNegativeButton("Reject") { _, _ ->` |
| 7278 | `showFullScreenPhoto` | `setOnClickListener { onClick() }` |
| 7299 | `showFullScreenPhoto` | `image.onSingleTapUp = {` |
| 7303 | `showFullScreenPhoto` | `image.onLongPress = {` |
| 7305 | `showFullScreenPhoto` | `.setItems(arrayOf("Save to gallery", "Share", "Close")) { _, i ->` |
| 7353 | `showFullScreenPhoto` | `override fun onScale(detector: android.view.ScaleGestureDetector): Boolean {` |
| 7367 | `showFullScreenPhoto` | `override fun onSingleTapConfirmed(e: android.view.MotionEvent): Boolean {` |
| 7371 | `showFullScreenPhoto` | `override fun onDoubleTap(e: android.view.MotionEvent): Boolean {` |
| 7380 | `showFullScreenPhoto` | `override fun onLongPress(e: android.view.MotionEvent) {` |
| 7446 | `showFullScreenPhoto` | `override fun onTouchEvent(event: android.view.MotionEvent): Boolean {` |

Final indexed XML controls: **46**; event/gesture/registration sites: **112**. Unbound button-like controls: **[]**.

## Functions and state coverage

| Function group | Reviewed path | Validation and limit |
|---|---|---|
| Login and storage | photo selection/password, local KDF, storage Retry/Close, original identity Retry/Close | single auth request, busy form, fallback key parity; Activity callbacks require device |
| Navigation | drawer open/close, back/gesture Back, contact click/long-click, QR result, chat title, search/clear | IDs validated, drafts owned by chat, no literal browser links or tabs in native layout |
| Messaging | Send, Reply/Cancel, copy text, local message/contact delete, history/read receipts | ownership/duplicate/draft tests; existing incoming persistence/delivery/tombstone tests; server rules tests |
| Contacts and groups | banner Add, Add screen Save, rename/delete, group Create/Manage/Save/Leave/Delete, member checkboxes | invalid IDs/text/name/roster fail before dispatch; rename retains unsaved members; callable role tests |
| Push | notification content tap, foreground/cold/new intent, deferred message fetch, token refresh | queue waits for core/local login/unlock/lease; active call defers route; actual FCM not exercised |
| Calls | Call/Accept/Decline/Cancel/End, mic/speaker, foreground-service End | source ownership/permissions and existing voice resource/lease tests; real audio/network needs two devices |
| Photos | Attach, picker, incoming Accept/Reject, bubble open, Save/Share/Close, tap/longpress/zoom/pan | picker captures recipient/lease and rechecks after IO; group photos unsupported; runtime picker/gestures not exercised |
| Security | App lock, set/change/disable PIN, Unlock, biometric | core-bound overlay, single PIN hash off UI thread, existing KDF keys preserved; biometric/OEM needs device |
| Backup | export/current key/password, import/current/password/legacy photo, system file pickers | existing envelope/selection/restore tests; group listeners resume after restore; external providers need device |
| Updates and diagnostics | stable/beta check, download/install/later/cancel, install settings, beta log share | existing update integrity/job tests; actual install/share not exercised |
| Logout | confirmation and cancel | source teardown invalidates jobs/leases/pending push; no real account erased |

For every row: source has the event wiring and state guard, but an OS/runtime click, actual z-order, network result, loading/error rendering and process resurrection have **not** all been executed on Android. No JavaScript, DOM z-index or pointer-events exists in this native app. Source inspection found the intentional last-child PIN overlay; no hidden universal touch interceptor was established. Composer geometry uses baselineAligned=false; visual clipping is not measured without a rendered screen.
