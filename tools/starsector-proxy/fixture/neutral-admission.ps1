# In-memory structural preflight only. No file/process access, staging or authority issuance.
# Requires pwsh/PowerShell 7 with System.Text.Json; Windows PowerShell 5.1 is not supported.
# The fixed mod identities mirror neutral-recipe.mjs; source tests cover cross-language parity.
function Test-NeutralAdmissionMetadata {
 param([Parameter(Mandatory)]$Json)
 $ErrorActionPreference='Stop'
 if($Json-isnot[string]-or$Json.Length-lt2-or$Json.Length-gt16384){throw 'Neutral metadata refused: JSON byte bound'}
 $utf8=[Text.UTF8Encoding]::new($false,$true)
 if($utf8.GetByteCount($Json)-gt16384){throw 'Neutral metadata refused: JSON byte bound'}
 $options=[Text.Json.JsonDocumentOptions]::new();$options.MaxDepth=32
 $text=if($Json[0]-eq[char]0xFEFF){$Json.Substring(1)}else{$Json}
 $document=[Text.Json.JsonDocument]::Parse($text,$options)
 function Assert-NeutralMetadataFields($Element,[string[]]$Names) {
  if($Element.ValueKind-ne[Text.Json.JsonValueKind]::Object){throw 'Neutral metadata refused: closed record required'}
  $remaining=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
  foreach($name in $Names){[void]$remaining.Add($name)}
  foreach($property in $Element.EnumerateObject()){
   # Remove fails for duplicate, escaped duplicate, case alias or unknown key.
   if(!$remaining.Remove($property.Name)){throw 'Neutral metadata refused: closed or duplicate field'}
  }
  if($remaining.Count-ne0){throw 'Neutral metadata refused: missing field'}
 }
 function Assert-NeutralMetadataString($Element,[string]$Expected) {
  if($Element.ValueKind-ne[Text.Json.JsonValueKind]::String){throw 'Neutral metadata refused: fixed identity required'}
  $actual=$Element.GetString()
  $identityMatches=[StringComparer]::Ordinal.Equals($actual,$Expected)
  if(!$identityMatches){throw 'Neutral metadata refused: fixed identity required'}
 }
 function Assert-NeutralMetadataNumber($Element,[double]$Minimum,[double]$Maximum) {
  if($Element.ValueKind-ne[Text.Json.JsonValueKind]::Number){throw 'Neutral metadata refused: integer required'}
  $number=$Element.GetDouble()
  if([double]::IsNaN($number)-or[double]::IsInfinity($number)-or$number-lt$Minimum-or$number-gt$Maximum-or[Math]::Truncate($number)-ne$number){throw 'Neutral metadata refused: integer bound'}
 }
 function Assert-NeutralMetadataFalse($Element) {
  if($Element.ValueKind-ne[Text.Json.JsonValueKind]::False){throw 'Neutral metadata refused: false declaration required'}
 }
 try {
  $value=$document.RootElement
  $fields=@('schemaVersion','kind','profile','gameVersion','protocol','host','mods','save','authority')
  $rc10Profile='NEUTRAL_ACK32_RC10_SYNTHETIC_V1'
  $rc10Game='0.98.5a-RC10'
  $rc10ModVersion='0.0.0-synthetic-rc10'
  $isRc10=$false
  if($value.ValueKind-eq[Text.Json.JsonValueKind]::Object){
   # Select a field set before validation, then reject duplicates before using any declarations.
   foreach($property in $value.EnumerateObject()){
    if([StringComparer]::Ordinal.Equals($property.Name,'profile')-and
        $property.Value.ValueKind-eq[Text.Json.JsonValueKind]::String-and
        [StringComparer]::Ordinal.Equals($property.Value.GetString(),$rc10Profile)){$isRc10=$true}
   }
  }
  $neutralProfileId='NEUTRAL_ACK32_TOT_NEX_V1';$game='0.98a-RC8'
  if($isRc10){
   $fields+=@('api','companion')
   $neutralProfileId=$rc10Profile;$game=$rc10Game
  }
  Assert-NeutralMetadataFields $value $fields
  Assert-NeutralMetadataNumber ($value.GetProperty('schemaVersion')) 1 1
  foreach($pair in @(@('kind','NEUTRAL_ACK32_METADATA_PREFLIGHT_V1'),@('profile',$neutralProfileId),@('gameVersion',$game),@('protocol','neutral-probe-v1-ack32'))){
   Assert-NeutralMetadataString ($value.GetProperty($pair[0])) $pair[1]
  }
  if($isRc10){
   $api=$value.GetProperty('api')
   Assert-NeutralMetadataFields $api @('kind','gameVersion')
   Assert-NeutralMetadataString ($api.GetProperty('kind')) 'SYNTHETIC_STOCK_API'
   Assert-NeutralMetadataString ($api.GetProperty('gameVersion')) $rc10Game
   $companion=$value.GetProperty('companion')
   Assert-NeutralMetadataFields $companion @('id','version','gameVersion')
   Assert-NeutralMetadataString ($companion.GetProperty('id')) 'nf_test_rc10_companion'
   Assert-NeutralMetadataString ($companion.GetProperty('version')) $rc10ModVersion
   Assert-NeutralMetadataString ($companion.GetProperty('gameVersion')) $rc10Game
  }
  $hostValue=$value.GetProperty('host')
  Assert-NeutralMetadataFields $hostValue @('path','bytes','sha256','sourceCommit')
  Assert-NeutralMetadataString ($hostValue.GetProperty('path')) 'diagnostic/nf-sidecar.exe'
  Assert-NeutralMetadataNumber ($hostValue.GetProperty('bytes')) 1 67108864
  foreach($pair in @(@('sha256','\A[a-f0-9]{64}\z'),@('sourceCommit','\A[a-f0-9]{40}\z'))){
   $element=$hostValue.GetProperty($pair[0])
   if($element.ValueKind-ne[Text.Json.JsonValueKind]::String-or$element.GetString()-cnotmatch$pair[1]){throw 'Neutral metadata refused: host identity declaration'}
  }
  $expected=[Collections.Generic.Dictionary[string,string]]::new([StringComparer]::Ordinal)
  foreach($pair in @(@('MagicLib','1.5.6'),@('aotd_theory_of_toolbox','1.0.11'),@('ashlib','2.2.3'),@('bmo','2.1.0'),@('lw_lazylib','3.0.0'),@('nexerelin','0.12.2c'),@('near_future_probe','0.1.0'))){$expected.Add($pair[0],$pair[1])}
  $rc10Dependencies=[Collections.Generic.Dictionary[string,string[]]]::new([StringComparer]::Ordinal)
  $rc10Dependencies.Add('nf_test_rc10_core', [string[]]@())
  $rc10Dependencies.Add('nf_test_rc10_content', [string[]]@('nf_test_rc10_core'))
  $rc10Dependencies.Add('nf_test_rc10_companion', [string[]]@('nf_test_rc10_content'))
  $modFields=@('id','version')
  $modCount=$expected.Count
  if($isRc10){
   $modFields+='dependencies'
   $modCount=$rc10Dependencies.Count
  }
  $mods=$value.GetProperty('mods')
  if($mods.ValueKind-ne[Text.Json.JsonValueKind]::Array-or$mods.GetArrayLength()-ne$modCount){throw 'Neutral metadata refused: exact profile mod census'}
  foreach($mod in $mods.EnumerateArray()){
   Assert-NeutralMetadataFields $mod $modFields
   $id=$mod.GetProperty('id');$version=$mod.GetProperty('version')
   if($id.ValueKind-ne[Text.Json.JsonValueKind]::String-or$version.ValueKind-ne[Text.Json.JsonValueKind]::String){throw 'Neutral metadata refused: mod strings required'}
   $name=$id.GetString()
   if($isRc10){
    if(!$rc10Dependencies.ContainsKey($name)){throw 'Neutral metadata refused: synthetic RC10 mod identity'}
    Assert-NeutralMetadataString $version $rc10ModVersion
    $required=$rc10Dependencies[$name]
    $dependencies=$mod.GetProperty('dependencies')
    if($dependencies.ValueKind-ne[Text.Json.JsonValueKind]::Array-or$dependencies.GetArrayLength()-ne$required.Length){
     throw 'Neutral metadata refused: synthetic RC10 mod dependencies'
    }
    $index=0
    foreach($dependency in $dependencies.EnumerateArray()){
     Assert-NeutralMetadataString $dependency $required[$index]
     $index++
    }
    [void]$rc10Dependencies.Remove($name)
   }else{
    if(!$expected.ContainsKey($name) -or ![StringComparer]::Ordinal.Equals($expected[$name],$version.GetString())){throw 'Neutral metadata refused: neutral mod identity/version'}
    [void]$expected.Remove($name)
   }
  }
  $save=$value.GetProperty('save');Assert-NeutralMetadataFields $save @('compressed','nativeCreatedProof')
  Assert-NeutralMetadataFalse ($save.GetProperty('compressed'))
  Assert-NeutralMetadataFalse ($save.GetProperty('nativeCreatedProof'))
  $authority=$value.GetProperty('authority');$names=@('artifactReuse','staging','seed','launch','native')
  Assert-NeutralMetadataFields $authority $names
  foreach($name in $names){Assert-NeutralMetadataFalse ($authority.GetProperty($name))}
  # Never persist this result or treat caller-declared hashes as clean artifact provenance.
  return [pscustomobject][ordered]@{schemaVersion=1;kind='NEUTRAL_ACK32_VALIDATION_ONLY_V1';profile=$neutralProfileId;validationOnly=$true;artifactTrust='UNESTABLISHED';artifactReuseAdmitted=$false;runtimeAssetsCopied=$false;stagingAdmitted=$false;seedCreated=$false;nativeCreatedProof=$false;launchAdmitted=$false;nativeAuthority=$false;nativeAcceptance='UNPROVED'}
 } finally {$document.Dispose()}
}
