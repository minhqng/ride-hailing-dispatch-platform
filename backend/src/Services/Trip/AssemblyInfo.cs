using System.Runtime.CompilerServices;

// Slice-1 domain seams: Trip.Rehydrate is intentionally internal so
// production HTTP/application callers must go through intent operations while
// Trip.Tests verifies the aggregate directly. Trip.TransitionTo is private:
// the generic transition core must not be callable by arbitrary production
// code; tests reach it only through a test-only reflection helper.
[assembly: InternalsVisibleTo("Trip.Tests")]
