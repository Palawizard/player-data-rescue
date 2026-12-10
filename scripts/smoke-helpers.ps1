# Helpers of the production smoke test that take everything they need as parameters, so that
# scripts/test-script-helpers.ps1 can test them without a server. Dot-sourced by prod-smoke.ps1.
# Works on Windows PowerShell 5.1 and on PowerShell 7.

function Get-SmokeServerProperties {
    param([int]$ServerPort, [int]$RconPort, [string]$RconPassword)
    return @(
        'online-mode=false'
        'white-list=false'
        # Only this machine can join the offline-mode server or reach RCON, whose password is public.
        'server-ip=127.0.0.1'
        "server-port=$ServerPort"
        'enable-rcon=true'
        "rcon.port=$RconPort"
        "rcon.password=$RconPassword"
        'view-distance=4'
        'simulation-distance=4'
        'spawn-protection=0'
        # The join client never falls: on a world whose spawn is above the ground, the server
        # would kick it for flying before a scenario ends.
        'allow-flight=true'
        'level-name=smokeworld'
    )
}
