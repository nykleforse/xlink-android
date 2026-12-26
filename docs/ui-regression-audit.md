# Composer repairs and interface audit

Reported: focused composer border is clipped; Send does not work.

Confirmed source causes: identity failure disables Send without restoration on
success; send failures write to hidden technical status views; the composer uses
baseline alignment across a multiline EditText and icon Buttons. Pending send
callbacks also clear a changed/current chat draft instead of only the sent draft.

Plan: centralize composer availability and request completion, show concise
localized feedback, preserve changed drafts and identity boundaries, disable
baseline alignment on the geometric composer row. Keep multiline Enter behavior.
Regression tests cover identity retry, send failure, stale callbacks and drafts.

Audit scope: login, drawer, navigation, contact search, chat search, composer,
reply cancellation, attachment/QR entry, lock and call controls. Real contact
messages, calls, backup restoration and logout require a controlled test target;
do not send messages to real contacts or erase user data during UI smoke checks.

Device verification is pending USB reconnection. No device check is claimed
from static inspection or JVM tests.
