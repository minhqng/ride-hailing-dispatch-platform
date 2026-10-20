# `:data`

Data layer repositories, HTTP DTOs/mappers, app-private DataStore references,
and Android location adapters depend on `:domain` ports. Owner: D (platform),
A/B/C (vertical repositories).

Driver state reads authenticate and bind the returned Driver identity before
reusing a persisted server grant. A different positive server epoch retires the
local grant and exposes recovery; GET never requests a replacement grant.
Foreground Home reconciliation resumes AVAILABLE tracking only after matching
positive epoch, permissions and location services are confirmed. OFFLINE does
not resume; RESERVED/ON_TRIP reads do not start a new collector. A failed
foreground-service start stops capture and surfaces an error.

Recovery is an explicit action. A pending request UUID and its original epoch /
version expectations survive process death and logout, partitioned by the
server-authenticated Driver ID. Returning to A after using B reconciles A's
original request through authenticated lookup before any replacement command.
Only these noncredential operation references survive account switching; local
grants and offline command intent are cleared. The grant DataStore is excluded
from backup and device transfer by the app's XML rules. This is app-private
storage, not a credential vault; authentication remains fail-closed until the
production Identity wire is implemented.

Local generations fence callbacks independently of server epochs. The singleton
store retains an in-memory generation high-water mark across in-process
preferences clearing. OS clear-app-data terminates callbacks with the process.
Logout synchronously stops capture, cancels in-flight uploader work, clears
buffers, and invalidates identities without changing Driver/Trip business state.
Each transmitted sample is rechecked against the current session and epoch;
retired samples are discarded without relabeling them. Already dispatched HTTP
requests remain subject to the server's epoch fence.
