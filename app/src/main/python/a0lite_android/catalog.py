"""The built-in Connector Library: remote MCP servers the app can install in one tap.

Pure data plus the small view helpers the Connectors screen needs. Every endpoint is
a hosted https MCP server from the vendor's own documentation (no local stdio servers,
no proxies, nothing invented); `auth` says how the connector authenticates: "none"
(open servers), "oauth" (browser sign-in through the app), "bearer" (a token in the
Authorization header) or "api-key" (the connector's own secret header field). Imports
cleanly off-device, so the host tests can check the whole catalog.
"""

# The ten shelf names of the library, in display order. Entries list one or more.
CATEGORIES = (
    "Developer Tools",
    "GitHub & Git",
    "Productivity",
    "Databases",
    "Browser Automation",
    "File Management",
    "Cloud Services",
    "AI & Research",
    "Communication",
    "Utilities",
)

_AUTH_KINDS = ("none", "oauth", "bearer", "api-key")

# One entry per server. `added` is recency in the library (1 = newest, larger = older);
# `featured` and `popular` drive the front page; `docs` is the vendor's own page.
CONNECTORS = [
    {
        "id": "github",
        "name": "GitHub",
        "publisher": "GitHub",
        "description": ("The official GitHub server: repositories, issues, pull requests, "
                        "Actions runs and code search, with your GitHub account."),
        "endpoint": "https://api.githubcopilot.com/mcp",
        "auth": "oauth",
        "scopes": ["repo", "read:org", "read:user"],
        "categories": ["GitHub & Git", "Developer Tools"],
        "featured": True,
        "popular": True,
        "added": 12,
        "docs": "https://docs.github.com/en/copilot/customizing-copilot/extending-copilot-chat-with-mcp",
        "version": "1.0.0",
        # GitHub offers no Dynamic Client Registration: the user registers their own
        # OAuth App and enters its client ID and client secret in connector settings.
        "registration": "pre-registered",
        "authAlternatives": ["bearer"],
        "authAlternativesNote": ("No OAuth App of your own? A GitHub personal access token "
                                 "(classic or fine-grained, with the repo scope) also works: "
                                 "connect with the token instead of OAuth."),
        "docsUrl": "https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/creating-an-oauth-app",
    },
    {
        "id": "gitlab",
        "name": "GitLab",
        "publisher": "GitLab",
        "description": ("The official GitLab server for gitlab.com and self-managed "
                        "instances: projects, merge requests, issues and pipelines with a "
                        "personal access token (mcp scope)."),
        "endpoint": "https://gitlab.com/api/v4/mcp",
        "auth": "bearer",
        "scopes": [],
        "categories": ["GitHub & Git"],
        "featured": False,
        "popular": True,
        "added": 9,
        "docs": "https://docs.gitlab.com/user/model_context_protocol/mcp_server/",
        "version": "17.2",
    },
    {
        "id": "deepwiki",
        "name": "DeepWiki",
        "publisher": "Cognition (Devin)",
        "description": ("Ask questions about any public GitHub repository and get answers "
                        "grounded in its DeepWiki structure and code. No account needed."),
        "endpoint": "https://mcp.deepwiki.com/mcp",
        "auth": "none",
        "scopes": [],
        "categories": ["AI & Research", "GitHub & Git"],
        "featured": True,
        "popular": True,
        "added": 6,
        "docs": "https://docs.devin.ai/work-with-devin/deepwiki-mcp",
        "version": "1.0.0",
    },
    {
        "id": "context7",
        "name": "Context7",
        "publisher": "Upstash",
        "description": ("Up-to-date documentation for thousands of libraries and "
                        "frameworks, pulled into the conversation instead of stale training "
                        "data. Keyless with lower limits, or with an API key."),
        "endpoint": "https://mcp.context7.com/mcp",
        "auth": "api-key",
        "scopes": [],
        "categories": ["Developer Tools", "AI & Research"],
        "featured": True,
        "popular": True,
        "added": 11,
        "docs": "https://github.com/upstash/context7",
        "version": "1.0.0",
    },
    {
        "id": "microsoft-learn",
        "name": "Microsoft Learn",
        "publisher": "Microsoft",
        "description": ("Official Microsoft documentation, code samples and training "
                        "content for .NET, Azure, TypeScript and more. No account needed."),
        "endpoint": "https://learn.microsoft.com/api/mcp",
        "auth": "none",
        "scopes": [],
        "categories": ["Developer Tools", "AI & Research"],
        "featured": False,
        "popular": False,
        "added": 5,
        "docs": "https://learn.microsoft.com/en-us/training/support/mcp",
        "version": "1.0.0",
    },
    {
        "id": "sentry",
        "name": "Sentry",
        "publisher": "Sentry",
        "description": ("Search errors and traces, triage issues and read project docs for "
                        "your Sentry organizations, scoped to one project or the whole org."),
        "endpoint": "https://mcp.sentry.dev/mcp",
        "auth": "oauth",
        "scopes": ["org:read", "project:read", "event:read"],
        "categories": ["Developer Tools"],
        "featured": False,
        "popular": True,
        "added": 10,
        "docs": "https://mcp.sentry.dev/",
        "version": "1.0.0",
    },
    {
        "id": "stripe",
        "name": "Stripe",
        "publisher": "Stripe",
        "description": ("Payments operations against your Stripe account: balances, "
                        "charges, refunds, customers and payouts. Use an Agent API key, not "
                        "a full-access secret key."),
        "endpoint": "https://mcp.stripe.com",
        "auth": "bearer",
        "scopes": [],
        "categories": ["Developer Tools", "Cloud Services"],
        "featured": False,
        "popular": True,
        "added": 10,
        "docs": "https://docs.stripe.com/mcp",
        "version": "1.0.0",
    },
    {
        "id": "hugging-face",
        "name": "Hugging Face",
        "publisher": "Hugging Face",
        "description": ("Search models, datasets and Spaces on the Hub and call Inference "
                        "Providers, signed in with your Hugging Face account."),
        "endpoint": "https://huggingface.co/mcp",
        "auth": "oauth",
        "scopes": [],
        "categories": ["AI & Research"],
        "featured": False,
        "popular": True,
        "added": 7,
        "docs": "https://huggingface.co/docs/hub/mcp",
        "version": "1.0.0",
    },
    {
        "id": "notion",
        "name": "Notion",
        "publisher": "Notion",
        "description": ("The official Notion server: search, read, create and update pages, "
                        "databases and comments in your workspace."),
        "endpoint": "https://mcp.notion.com/mcp",
        "auth": "oauth",
        "scopes": ["read_content", "update_content", "insert_content"],
        "categories": ["Productivity"],
        "featured": True,
        "popular": True,
        "added": 12,
        "docs": "https://developers.notion.com/docs/mcp",
        "version": "1.0.0",
    },
    {
        "id": "linear",
        "name": "Linear",
        "publisher": "Linear",
        "description": ("Create and search Linear issues, move them between statuses and "
                        "work with projects and cycles from the chat."),
        "endpoint": "https://mcp.linear.app/mcp",
        "auth": "oauth",
        "scopes": ["read", "write"],
        "categories": ["Productivity"],
        "featured": False,
        "popular": True,
        "added": 11,
        "docs": "https://linear.app/developers/mcp",
        "version": "1.0.0",
    },
    {
        "id": "asana",
        "name": "Asana",
        "publisher": "Asana",
        "description": ("Manage Asana tasks, projects, subtasks, comments and attachments "
                        "with the v2 server, which searches its own tools to stay small."),
        "endpoint": "https://mcp.asana.com/v2/mcp",
        "auth": "oauth",
        "scopes": ["default"],
        "categories": ["Productivity"],
        "featured": False,
        "popular": False,
        "added": 4,
        "docs": "https://developers.asana.com/docs/using-asanas-mcp-server",
        "version": "2.0",
    },
    {
        "id": "atlassian",
        "name": "Atlassian Jira & Confluence",
        "publisher": "Atlassian",
        "description": ("Search and update Jira issues and read Confluence pages across "
                        "your Atlassian cloud site, with your Atlassian account."),
        "endpoint": "https://mcp.atlassian.com/v1/mcp",
        "auth": "oauth",
        "scopes": ["read:jira-work", "write:jira-work", "read:confluence-content.summary",
                   "offline_access"],
        "categories": ["Productivity"],
        "featured": False,
        "popular": True,
        "added": 12,
        "docs": "https://developer.atlassian.com/cloud/mcp/",
        "version": "1.0.0",
    },
    {
        "id": "figma",
        "name": "Figma",
        "publisher": "Figma",
        "description": ("Bring designs into the conversation: design context, code "
                        "connections and screenshots from your Figma files."),
        "endpoint": "https://mcp.figma.com/mcp",
        "auth": "oauth",
        "scopes": [],
        "categories": ["Productivity"],
        "featured": False,
        "popular": True,
        "added": 3,
        "docs": "https://developers.figma.com/docs/figma-mcp-server/",
        "version": "1.0.0",
    },
    {
        "id": "zapier",
        "name": "Zapier",
        "publisher": "Zapier",
        "description": ("Reach thousands of apps through one connector: the actions you "
                        "configured on mcp.zapier.com run from the chat, signed in with "
                        "your Zapier account."),
        "endpoint": "https://mcp.zapier.com/api/mcp/mcp",
        "auth": "oauth",
        "scopes": [],
        "categories": ["Productivity", "Utilities"],
        "featured": False,
        "popular": True,
        "added": 9,
        "docs": "https://docs.zapier.com/mcp/overview/how-connections-work",
        "version": "1.0.0",
    },
    {
        "id": "supabase",
        "name": "Supabase",
        "publisher": "Supabase",
        "description": ("Manage your Supabase projects: run SQL, design tables, read logs "
                        "and deploy edge functions against your Postgres."),
        "endpoint": "https://mcp.supabase.com/mcp",
        "auth": "oauth",
        "scopes": [],
        "categories": ["Databases"],
        "featured": False,
        "popular": True,
        "added": 12,
        "docs": "https://supabase.com/docs/guides/ai-tools/mcp",
        "version": "1.0.0",
    },
    {
        "id": "motherduck",
        "name": "MotherDuck (DuckDB)",
        "publisher": "MotherDuck",
        "description": ("Query MotherDuck, local DuckDB files and S3-hosted databases with "
                        "SQL, read-only or read-write, from the chat."),
        "endpoint": "https://api.motherduck.com/mcp",
        "auth": "oauth",
        "scopes": [],
        "categories": ["Databases"],
        "featured": False,
        "popular": False,
        "added": 4,
        "docs": "https://motherduck.com/docs/key-tasks/ai-and-motherduck/mcp-workflows/mcp-setup/",
        "version": "1.0.0",
    },
    {
        "id": "browserbase",
        "name": "Browserbase",
        "publisher": "Browserbase",
        "description": ("Drive a cloud browser: navigate, click, fill forms, take "
                        "screenshots and extract data from any web page. Your Browserbase "
                        "API key is sent with every call."),
        "endpoint": "https://mcp.browserbase.com/mcp",
        "auth": "api-key",
        "scopes": [],
        "categories": ["Browser Automation"],
        "featured": False,
        "popular": True,
        "added": 10,
        "docs": "https://docs.browserbase.com/integrations/mcp/setup",
        "version": "1.0.0",
    },
    {
        "id": "firecrawl",
        "name": "Firecrawl",
        "publisher": "Firecrawl",
        "description": ("Scrape, search and crawl the web into clean markdown for the "
                        "agent; a limited keyless tier needs no account, an API key lifts "
                        "the limits."),
        "endpoint": "https://mcp.firecrawl.dev/v2/mcp",
        "auth": "bearer",
        "scopes": [],
        "categories": ["Browser Automation", "AI & Research"],
        "featured": False,
        "popular": True,
        "added": 11,
        "docs": "https://docs.firecrawl.dev/",
        "version": "2.0",
    },
    {
        "id": "box",
        "name": "Box",
        "publisher": "Box",
        "description": ("Search, read, ask questions about and manage files and folders in "
                        "your Box enterprise content, with your Box account."),
        "endpoint": "https://mcp.box.com/mcp",
        "auth": "oauth",
        "scopes": [],
        "categories": ["File Management"],
        "featured": False,
        "popular": True,
        "added": 3,
        "docs": "https://developer.box.com/guides/box-mcp",
        "version": "1.0.0",
    },
    {
        "id": "cloudflare",
        "name": "Cloudflare",
        "publisher": "Cloudflare",
        "description": ("Operate your Cloudflare account: Workers, DNS, R2, KV and Zero "
                        "Trust configuration from the chat, with your Cloudflare account."),
        "endpoint": "https://mcp.cloudflare.com/mcp",
        "auth": "oauth",
        "scopes": ["account:read"],
        "categories": ["Cloud Services", "Developer Tools"],
        "featured": False,
        "popular": True,
        "added": 13,
        "docs": "https://developers.cloudflare.com/agents/model-context-protocol/cloudflare/servers-for-cloudflare/",
        "version": "1.0.0",
    },
    {
        "id": "aws-knowledge",
        "name": "AWS Knowledge",
        "publisher": "Amazon Web Services",
        "description": ("Up-to-date AWS documentation, news and pricing, served by "
                        "Amazon's managed server. No account needed."),
        "endpoint": "https://knowledge-mcp.global.api.aws",
        "auth": "none",
        "scopes": [],
        "categories": ["Cloud Services", "AI & Research"],
        "featured": False,
        "popular": False,
        "added": 3,
        "docs": "https://awslabs.github.io/mcp/",
        "version": "1.0.0",
    },
    {
        "id": "vercel",
        "name": "Vercel",
        "publisher": "Vercel",
        "description": ("Deployments, projects, domains, logs and DNS for your Vercel "
                        "projects, searched and changed from the chat."),
        "endpoint": "https://mcp.vercel.com",
        "auth": "oauth",
        "scopes": [],
        "categories": ["Cloud Services", "Developer Tools"],
        "featured": False,
        "popular": False,
        "added": 8,
        "docs": "https://vercel.com/docs/mcp",
        "version": "1.0.0",
    },
    {
        "id": "exa",
        "name": "Exa",
        "publisher": "Exa",
        "description": ("Web search built for agents: semantic and keyword search, page "
                        "contents and related links. A limited keyless tier needs no "
                        "account, an API key lifts the limits."),
        "endpoint": "https://mcp.exa.ai/mcp",
        "auth": "api-key",
        "scopes": [],
        "categories": ["AI & Research", "Utilities"],
        "featured": False,
        "popular": True,
        "added": 10,
        "docs": "https://exa.ai/docs/get-started/exa-mcp",
        "version": "1.0.0",
    },
    {
        "id": "perplexity",
        "name": "Perplexity",
        "publisher": "Perplexity",
        "description": ("Ask Perplexity's models for cited, up-to-date answers and deep "
                        "research, with your Perplexity API key."),
        "endpoint": "https://api.perplexity.ai/mcp",
        "auth": "bearer",
        "scopes": [],
        "categories": ["AI & Research"],
        "featured": False,
        "popular": True,
        "added": 2,
        "docs": "https://docs.perplexity.ai/docs/get-started/integrations/mcp-server",
        "version": "1.0.0",
    },
    {
        "id": "slack",
        "name": "Slack",
        "publisher": "Salesforce (Slack)",
        "description": ("The official Slack server: read channels, threads and DMs and "
                        "send messages in your workspace, with your Slack account."),
        "endpoint": "https://mcp.slack.com/mcp",
        "auth": "oauth",
        "scopes": ["chat:write", "channels:history", "channels:read", "users:read"],
        "categories": ["Communication"],
        "featured": True,
        "popular": True,
        "added": 4,
        "docs": "https://api.slack.com/mcp",
        "version": "1.0.0",
    },
    {
        "id": "intercom",
        "name": "Intercom",
        "publisher": "Intercom",
        "description": ("Search conversations, contacts and companies and reply to users "
                        "in your Intercom workspace, with your Intercom account."),
        "endpoint": "https://mcp.intercom.com/mcp",
        "auth": "oauth",
        "scopes": [],
        "categories": ["Communication"],
        "featured": False,
        "popular": False,
        "added": 2,
        "docs": "https://www.intercom.com/integrations/connectors/intercom-mcp-server",
        "version": "1.0.0",
    },
]


def get(cid):
    """The catalog entry with this id, or None when the id is not in the library."""
    for entry in CONNECTORS:
        if entry["id"] == str(cid or ""):
            return entry
    return None


def by_category(name):
    """Every entry that carries this shelf, in catalog order (empty for an unknown one)."""
    return [entry for entry in CONNECTORS if name in entry["categories"]]


def search(query):
    """Entries matching the query (case-insensitive) over name, publisher, description
    and categories; an empty or missing query matches everything."""
    said = str(query or "").strip().lower()
    if not said:
        return list(CONNECTORS)
    found = []
    for entry in CONNECTORS:
        haystack = " ".join([entry["name"], entry["publisher"], entry["description"],
                             " ".join(entry["categories"])]).lower()
        if said in haystack:
            found.append(entry)
    return found


def view():
    """What the Connectors screen's front page shows: the featured, popular and newest
    eight, plus every shelf with its entry count."""
    return {
        "featured": [entry for entry in CONNECTORS if entry["featured"]],
        "popular": [entry for entry in CONNECTORS if entry["popular"]],
        "recent": sorted(CONNECTORS, key=lambda entry: entry["added"])[:8],
        "categories": [{"name": name, "count": len(by_category(name))} for name in CATEGORIES],
    }
