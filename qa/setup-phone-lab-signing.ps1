# Run on your own trusted Windows PC, not in GitHub Actions.
# Creates/reuses a permanent Phone Lab key outside the repo and sets only Lab secrets.
# Requires GitHub CLI (gh), repo admin access, and Java keytool (JDK or Android Studio JBR).
$ErrorActionPreference = 'Stop'
$Repo = 'flinswifey81-arch/Elsewhere'
$Alias = 'phone-lab'
$SecretNames = @(
    'ELSEWHERE_PHONE_LAB_KEYSTORE_BASE64',
    'ELSEWHERE_PHONE_LAB_STORE_PASSWORD',
    'ELSEWHERE_PHONE_LAB_KEY_ALIAS',
    'ELSEWHERE_PHONE_LAB_KEY_PASSWORD'
)
$Variable = 'ELSEWHERE_PHONE_LAB_CERT_SHA256'
$KeyDirectory = Join-Path $env:USERPROFILE '.elsewhere-signing'
$KeyFile = Join-Path $KeyDirectory 'phone-lab.p12'
$ProductionCert = '7c1fa02f0732d179d509d5333afa40933743e3c5dc8b70ef0aff2607c1e759f5'
$ghCommand = Get-Command gh.exe -ErrorAction SilentlyContinue
if (-not $ghCommand) { throw 'Install GitHub CLI and run gh auth login before running this script.' }
$Gh = $ghCommand.Source
$keytoolCommand = Get-Command keytool.exe -ErrorAction SilentlyContinue
$Keytool = if ($keytoolCommand) { $keytoolCommand.Source } else { $null }
if (-not $Keytool -and $env:JAVA_HOME) {
    $candidate = Join-Path $env:JAVA_HOME 'bin\keytool.exe'
    if (Test-Path $candidate) { $Keytool = $candidate }
}
if (-not $Keytool -and $env:ProgramFiles) {
    $candidate = Join-Path $env:ProgramFiles 'Android\Android Studio\jbr\bin\keytool.exe'
    if (Test-Path $candidate) { $Keytool = $candidate }
}
if (-not $Keytool) { throw 'Java keytool not found. Install a JDK (17 or 21) or Android Studio, and retry.' }

& $Gh auth status --hostname github.com
if ($LASTEXITCODE -ne 0) { throw 'Run gh auth login --hostname github.com first.' }
$secretJson = & $Gh secret list --repo $Repo --json name
if ($LASTEXITCODE -ne 0) { throw 'Could not list repository secret names. An authorized owner/admin login is required.' }
$secretInfo = @($secretJson | ConvertFrom-Json)
$variableJson = & $Gh variable list --repo $Repo --json name,value
if ($LASTEXITCODE -ne 0) { throw 'Could not read repository variables.' }
$existingPin = @($variableJson | ConvertFrom-Json | Where-Object { $_.name -eq $Variable } | ForEach-Object { $_.value })
$existingLabSecrets = @($secretInfo | Where-Object { $_.name -in $SecretNames })
$alreadyExists = Test-Path -LiteralPath $KeyFile
if (-not $alreadyExists -and ($existingPin.Count -gt 0 -or $existingLabSecrets.Count -gt 0)) {
    throw "A Lab signer is already configured or partly configured. Restore its existing private key to $KeyFile first; do not generate a replacement."
}
if (-not $alreadyExists) {
    Write-Host 'This is a first-install signer for the separate Phone Lab package only.'
    Write-Host "The permanent key will be saved locally at $KeyFile."
    if ((Read-Host 'Type CREATE to generate the dedicated key') -cne 'CREATE') { throw 'Cancelled before key creation.' }
}
function Read-PrivatePassword([string]$Prompt) {
    $secure = Read-Host -Prompt $Prompt -AsSecureString
    $ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try { [Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr) }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr); $secure.Dispose() }
}
function Set-LabSecret([string]$Name, [string]$Value) {
    if ($Name -notin $SecretNames) { throw 'Refusing to write a non-Lab secret.' }
    # Use exact stdin, not command-line arguments or echoing secret values.
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $Gh
    $psi.Arguments = "secret set $Name --repo $Repo"
    $psi.UseShellExecute = $false
    $psi.RedirectStandardInput = $true
    $process = [System.Diagnostics.Process]::Start($psi)
    try {
        $process.StandardInput.Write($Value)
        $process.StandardInput.Close()
        $process.WaitForExit()
        if ($process.ExitCode -ne 0) { throw "GitHub rejected secret $Name. Keep the local key; retry setup." }
    } finally { $process.Dispose() }
}

$password = $null
$confirm = $null
$keyBase64 = $null
$certFile = $null
try {
    $password = Read-PrivatePassword 'Phone Lab keystore password (save in your password manager)'
    if ($password.Length -lt 12 -or $password -notmatch '^[\x21-\x7e]+$') {
        throw 'Use at least 12 printable ASCII characters, without spaces. This avoids cross-platform keystore encoding issues.'
    }
    if (-not $alreadyExists) {
        $confirm = Read-PrivatePassword 'Confirm Phone Lab password'
        if ($password -cne $confirm) { throw 'Passwords do not match.' }
    }
    $env:PHONE_LAB_SIGN_PASS = $password
    if (-not $alreadyExists) {
        New-Item -ItemType Directory -Path $KeyDirectory -Force | Out-Null
        & $Keytool -genkeypair -keystore $KeyFile -storetype PKCS12 -storepass:env PHONE_LAB_SIGN_PASS -keypass:env PHONE_LAB_SIGN_PASS -alias $Alias -dname 'CN=Elsewhere Phone Lab' -keyalg RSA -keysize 3072 -validity 10000
        if ($LASTEXITCODE -ne 0) { throw 'Key generation failed. Do not delete or replace a previously valid key.' }
    }
    $certFile = [IO.Path]::GetTempFileName()
    & $Keytool -exportcert -keystore $KeyFile -storepass:env PHONE_LAB_SIGN_PASS -alias $Alias -file $certFile
    if ($LASTEXITCODE -ne 0) { throw 'Cannot open the key with that password and alias.' }
    $cert = (Get-FileHash -Algorithm SHA256 -LiteralPath $certFile).Hash.ToLowerInvariant()
    if ($cert -eq $ProductionCert) { throw 'Production certificate is forbidden.' }
    if ($existingPin.Count -gt 0 -and (($existingPin[0] -replace '[:\s]', '').ToLowerInvariant() -cne $cert)) {
        throw 'The local key does not match the existing Phone Lab certificate pin. Refusing to change the signer.'
    }
    Write-Host "Phone Lab public certificate SHA-256: $cert"
    Write-Host 'Keep a secure offline copy of the keystore and save the password separately.'
    if ((Read-Host 'Type CONFIGURE to store the dedicated key in encrypted GitHub repository secrets') -cne 'CONFIGURE') {
        throw 'Cancelled; the local key was retained and no signing secrets were changed.'
    }
    # Pin first so a partially completed setup can safely be retried with the same key.
    & $Gh variable set $Variable --repo $Repo --body $cert
    if ($LASTEXITCODE -ne 0) { throw 'Unable to set the certificate pin. No signing secrets were uploaded.' }
    $keyBase64 = [Convert]::ToBase64String([IO.File]::ReadAllBytes($KeyFile))
    Set-LabSecret $SecretNames[0] $keyBase64
    Set-LabSecret $SecretNames[1] $password
    Set-LabSecret $SecretNames[2] $Alias
    Set-LabSecret $SecretNames[3] $password
    Write-Host 'Dedicated Phone Lab secrets and certificate pin configured.'
    Write-Host 'Open https://github.com/flinswifey81-arch/Elsewhere/actions/workflows/build-testing-apk.yml'
    Write-Host 'Run workflow on work/persona-phone-immersion (not main).'
}
finally {
    if ($certFile -and (Test-Path -LiteralPath $certFile)) { Remove-Item -LiteralPath $certFile -Force }
    Remove-Item Env:PHONE_LAB_SIGN_PASS -ErrorAction SilentlyContinue
    $password = $null
    $confirm = $null
    $keyBase64 = $null
}
