package ai.agentzero.a0lite;

/** Match the catalog endpoint. A custom server with a familiar name still gets an initial. */
final class ConnectorIcons {
    private ConnectorIcons() {}

    static int forEndpoint(String url) {
        switch (url.endsWith("/") ? url.substring(0, url.length() - 1) : url) {
            case "https://mcp.asana.com/v2/mcp": return R.drawable.connector_asana;
            case "https://mcp.atlassian.com/v1/mcp": return R.drawable.connector_atlassian;
            case "https://knowledge-mcp.global.api.aws": return R.drawable.connector_aws_knowledge;
            case "https://mcp.box.com/mcp": return R.drawable.connector_box;
            case "https://mcp.browserbase.com/mcp": return R.drawable.connector_browserbase;
            case "https://mcp.cloudflare.com/mcp": return R.drawable.connector_cloudflare;
            case "https://mcp.context7.com/mcp": return R.drawable.connector_context7;
            case "https://mcp.deepwiki.com/mcp": return R.drawable.connector_deepwiki;
            case "https://mcp.exa.ai/mcp": return R.drawable.connector_exa;
            case "https://mcp.figma.com/mcp": return R.drawable.connector_figma;
            case "https://mcp.firecrawl.dev/v2/mcp": return R.drawable.connector_firecrawl;
            case "https://api.githubcopilot.com/mcp": return R.drawable.connector_github;
            case "https://gitlab.com/api/v4/mcp": return R.drawable.connector_gitlab;
            case "https://huggingface.co/mcp": return R.drawable.connector_hugging_face;
            case "https://mcp.intercom.com/mcp": return R.drawable.connector_intercom;
            case "https://mcp.linear.app/mcp": return R.drawable.connector_linear;
            case "https://learn.microsoft.com/api/mcp": return R.drawable.connector_microsoft_learn;
            case "https://api.motherduck.com/mcp": return R.drawable.connector_motherduck;
            case "https://mcp.notion.com/mcp": return R.drawable.connector_notion;
            case "https://api.perplexity.ai/mcp": return R.drawable.connector_perplexity;
            case "https://mcp.sentry.dev/mcp": return R.drawable.connector_sentry;
            case "https://mcp.slack.com/mcp": return R.drawable.connector_slack;
            case "https://mcp.stripe.com": return R.drawable.connector_stripe;
            case "https://mcp.supabase.com/mcp": return R.drawable.connector_supabase;
            case "https://mcp.vercel.com": return R.drawable.connector_vercel;
            case "https://mcp.zapier.com/api/mcp/mcp": return R.drawable.connector_zapier;
            default: return 0;
        }
    }
}
