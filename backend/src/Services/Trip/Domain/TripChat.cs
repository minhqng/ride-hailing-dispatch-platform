namespace Trip.Domain;

// Canonical sender roles for Trip-scoped chat. The role is derived from the
// authenticated principal and trip ownership/assignment, never from the
// request body.
public static class TripChatRoles
{
    public const string Rider = "RIDER";
    public const string Driver = "DRIVER";

    public static bool IsCanonical(string role) =>
        role is Rider or Driver;
}

// Transport-neutral chat body policy shared by the API and tests.
public static class TripChatRules
{
    public const int MaxBodyLength = 500;
    public const int MaxClientMessageIdLength = 64;
    public const int MaxMessagesPerMinute = 20;

    // Optional client-generated correlation key for send retries. Surrounding
    // whitespace is ignored; an empty value means "not supplied". The stored
    // key is exactly the trimmed value and is capped at 64 characters.
    public static bool TryNormalizeClientMessageId(string? raw, out string? clientMessageId)
    {
        clientMessageId = null;
        if (raw is null)
        {
            return true;
        }

        var trimmed = raw.Trim();
        if (trimmed.Length == 0)
        {
            return true;
        }

        if (trimmed.Length > MaxClientMessageIdLength)
        {
            return false;
        }

        clientMessageId = trimmed;
        return true;
    }

    // Trims surrounding whitespace, then requires 1..500 characters with no
    // control characters (including embedded newlines/tabs). The stored body
    // is exactly the trimmed value.
    public static bool TryNormalizeBody(string? raw, out string body)
    {
        body = string.Empty;
        if (string.IsNullOrWhiteSpace(raw))
        {
            return false;
        }

        var trimmed = raw.Trim();
        if (trimmed.Length is < 1 or > MaxBodyLength)
        {
            return false;
        }

        foreach (var character in trimmed)
        {
            if (char.IsControl(character))
            {
                return false;
            }
        }

        body = trimmed;
        return true;
    }
}
