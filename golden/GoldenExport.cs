using System.Text.Json.Nodes;

namespace ServiceLib.Tests.CoreConfig.V2ray;

/// <summary>
/// Copied into v2rayN's own test project by CI. Writes the configs that v2rayN generates for
/// golden/cases.json, so that the Kotlin port can be compared with them.
/// </summary>
public class GoldenExport
{
    [Test]
    public async Task Export()
    {
        var cases = Environment.GetEnvironmentVariable("GOLDEN_CASES");
        var assets = Environment.GetEnvironmentVariable("GOLDEN_ASSETS");
        var output = Environment.GetEnvironmentVariable("GOLDEN_DIR");
        if (cases is null || assets is null || output is null)
        {
            return;
        }

        Directory.CreateDirectory(output);
        foreach (var item in JsonNode.Parse(await File.ReadAllTextAsync(cases))!.AsArray())
        {
            var dns = item!["dns"]!;
            var config = CoreConfigTestFactory.CreateConfig(ECoreType.Xray);
            config.SimpleDNSItem = new SimpleDNSItem
            {
                UseSystemHosts = false,
                AddCommonHosts = Flag(dns, "addCommonHosts"),
                FakeIP = Flag(dns, "fakeIP"),
                GlobalFakeIp = Flag(dns, "globalFakeIp"),
                FakeIPRange = Text(dns, "fakeIPRange"),
                BlockBindingQuery = false,
                BlockAAAAQuery = Flag(dns, "blockAAAAQuery"),
                DirectDNS = Text(dns, "directDNS"),
                RemoteDNS = Text(dns, "remoteDNS"),
                BootstrapDNS = Text(dns, "bootstrapDNS"),
                Strategy4Freedom = Global.AsIs,
                Strategy4Proxy = Global.AsIs,
                Strategy4ProxyDial = Global.AsIs,
                ServeStale = Flag(dns, "serveStale"),
                ParallelQuery = Flag(dns, "parallelQuery"),
                Hosts = Text(dns, "hosts"),
                DirectExpectedIPs = Text(dns, "directExpectedIPs"),
            };
            CoreConfigTestFactory.BindAppManagerConfig(config);

            var node = CoreConfigTestFactory.CreateVmessNode(ECoreType.Xray, "n-main", "main");
            node.Address = "vps.example.com";
            var rules = item["rules"]?.ToJsonString()
                ?? await File.ReadAllTextAsync(Path.Combine(assets, Text(item, "preset")!));
            var context = CoreConfigTestFactory.CreateContext(config, node, ECoreType.Xray) with
            {
                RoutingItem = new RoutingItem
                {
                    Id = "golden",
                    Remarks = "golden",
                    RuleSet = rules,
                    DomainStrategy = Text(item, "domainStrategy"),
                    DomainStrategy4Singbox = string.Empty,
                    FinalOutboundTag = Text(item, "final"),
                },
                ProtectDomainList = ["vps.example.com"],
            };

            var result = new CoreConfigV2rayService(context).GenerateClientConfigContent();
            if (result.Success != true)
            {
                throw new InvalidOperationException($"{Text(item, "name")}: {result.Msg}");
            }
            await File.WriteAllTextAsync(Path.Combine(output, Text(item, "name") + ".json"), result.Data!.ToString());
        }
    }

    private static bool Flag(JsonNode node, string name) => node[name]?.GetValue<bool>() ?? false;

    private static string? Text(JsonNode node, string name) => node[name]?.GetValue<string>();
}
