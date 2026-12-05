// Private hand-over place of the real-account run in the FINAL Azure account (D-REAL-ACCOUNTS-15; docs/runbooks/real-accounts-final.md).
// The same pattern as infra/apsis-landing.bicep: standalone, deployed ONCE by the owner's laptop session (infra/scripts/ops-landing.sh)
// into its OWN resource group (default rg-aron-ops-landing), never by CI and never into rg-aron-<env>:
//   - the deploy identity of the pipeline, and the api, worker, web and migrate identities, have NO role here, so none of them
//     can read a roster or a password file with its own rights;
//   - the main storage account of the environment is unsuitable (public network default Allow; api and worker hold
//     account-scope Blob Data Contributor), hence this separate account;
//   - the group is the unit of deletion: when the accounts are handed over, deleting the group removes the files, their logs'
//     source and the roles in one step. The lifecycle rules below are the safety net, not the plan.
//
// What it creates: one StorageV2 account (Standard_LRS), shared-key access OFF (Microsoft Entra only; no account key and no SAS
// exist), anonymous access off, TLS 1.2, HTTPS only, network default DENY with the owner's IP address(es) allowed (remove them
// after the download) and a blob private endpoint for the job, soft delete 1 day, no versioning, diagnostic logs of every blob
// read, write and delete, and two private containers:
//   ops-input    bootstrap-admin.csv, master.csv, roster.csv, geo-radius.csv, products.csv, packshots.zip, passwords.csv: written by the owner, read by the ops-runner job
//   ops-output   <execution>/...: credential files, the master-load report, roster errors: written by the job, read by the owner
// Roles are assigned at CONTAINER scope only: the owner gets Storage Blob Data Contributor on both; the job's identity gets
// Storage Blob Data Reader on ops-input and Storage Blob Data Contributor on ops-output (it must delete a password blob whose
// transaction did not commit). Nobody gets a role on the account itself.
targetScope = 'resourceGroup'

@description('The FINAL subscription id, typed by the person deploying (never committed, never read from the signed-in context: that would always match). The deployment FAILS before anything is created when it is not the subscription the deployment runs in.')
param expectedSubscriptionId string
@minLength(2)
@maxLength(8)
param namePrefix string = 'aron'
param location string = resourceGroup().location
@description('Short suffix of globally unique names; empty = derived from the resource group id (same rule as lib/naming.bicep).')
@maxLength(8)
param nameSuffix string = ''
param tags object = {}

@description('Object ids of the Entra users who upload the inputs and download the credential files (the owner): Storage Blob Data Contributor on both containers.')
param ownerPrincipalIds array
@description('Public IPv4 addresses the owner works from (single addresses: Azure Storage does not accept /31 or /32 rules). Empty = nobody can reach the data plane from outside the VNet.')
param ownerIpAddresses array = []
@description('Object ids of the ops-runner job identity (output opsRunnerPrincipalId of apps.bicep): Reader on ops-input, Contributor on ops-output.')
param runnerPrincipalIds array = []
@description('Resource id of snet-pe in the platform VNet (output privateEndpointSubnetId of the network module). The job, inside that VNet, reaches the account through a blob private endpoint placed there. Empty = no endpoint: the job cannot reach the account.')
param privateEndpointSubnetId string = ''
@description('Resource id of the private DNS zone privatelink.blob.<storage suffix> in the platform resource group (output blobPrivateDnsZoneId).')
param blobPrivateDnsZoneId string = ''
@description('Delete input blobs this many days after their last write. master.csv and roster.csv hold names and phones: the runbook deletes them at the end; this is the safety net.')
@minValue(1)
@maxValue(30)
param inputDeleteAfterDays int = 30
@description('Delete output blobs (credential files) this many days after their last write. Two days at most: download them the day they are made.')
@minValue(1)
@maxValue(2)
param outputDeleteAfterDays int = 2
@description('Resource id of an existing Log Analytics workspace; empty = a small workspace is created here (30 days, 1 GB a day).')
param logAnalyticsWorkspaceId string = ''

var suffix = empty(nameSuffix) ? take(uniqueString(resourceGroup().id), 6) : nameSuffix
// Guard: int() of a non-number is an evaluation error, so a wrong subscription stops the deployment at validation, before the
// storage account (whose name carries the guard value, '' when the ids match) or anything else is created.
var subscriptionGuard = toLower(expectedSubscriptionId) == toLower(subscription().subscriptionId) ? '' : string(int('wrong-subscription-real-accounts-are-created-in-the-final-account-only'))
// 2 + at most 8 + 3 + at most 8 = 21 characters: inside the 24 of a storage account name.
var storageName = toLower('st${namePrefix}ops${suffix}${subscriptionGuard}')
var inputContainer = 'ops-input'
var outputContainer = 'ops-output'
var blobDataContributor = 'ba92f5b4-2d11-453d-a403-e96b0029c9fe'
var blobDataReader = '2a2b9908-6ea1-4ae2-8e65-a410df84e7d1'
var allTags = union(tags, { project: 'aron', component: 'ops-landing', 'data-class': 'confidential', lifecycle: 'delete-after-accounts-handover' })

resource ownLaw 'Microsoft.OperationalInsights/workspaces@2023-09-01' = if (empty(logAnalyticsWorkspaceId)) {
  name: 'log-${namePrefix}-ops-${suffix}'
  location: location
  tags: allTags
  properties: {
    sku: { name: 'PerGB2018' }
    retentionInDays: 30
    workspaceCapping: { dailyQuotaGb: 1 }
  }
}
var workspaceId = empty(logAnalyticsWorkspaceId) ? ownLaw!.id : logAnalyticsWorkspaceId

resource st 'Microsoft.Storage/storageAccounts@2024-01-01' = {
  name: storageName
  location: location
  tags: allTags
  kind: 'StorageV2'
  sku: { name: 'Standard_LRS' }
  properties: {
    accessTier: 'Hot'
    minimumTlsVersion: 'TLS1_2'
    supportsHttpsTrafficOnly: true
    allowBlobPublicAccess: false
    allowSharedKeyAccess: false
    defaultToOAuthAuthentication: true
    allowCrossTenantReplication: false
    allowedCopyScope: 'AAD'
    isSftpEnabled: false
    isLocalUserEnabled: false
    // Reachable from the listed owner addresses (upload and download only: remove them afterwards) and, for the job, through
    // the private endpoint below; every request still needs an Entra token. Trusted Microsoft services are excepted from the
    // firewall (as in apsis-landing.bicep): without that exception the firewall can block the lifecycle rules below, and the
    // 2-day and 30-day deletes would silently not run. The exception grants no data role: shared keys are off and nobody but
    // the owner and the job identity holds a blob role. The runbook's purge step stays mandatory either way.
    publicNetworkAccess: 'Enabled'
    networkAcls: {
      defaultAction: 'Deny'
      bypass: 'AzureServices'
      ipRules: [for ip in ownerIpAddresses: { value: ip, action: 'Allow' }]
    }
    encryption: {
      keySource: 'Microsoft.Storage'
      requireInfrastructureEncryption: false
      services: {
        blob: { enabled: true, keyType: 'Account' }
      }
    }
  }
}

// Soft delete one day (the shortest the service offers): a deleted credential file is gone for good a day later. No
// versioning and no change feed: no second copy of a password file may exist.
resource blobs 'Microsoft.Storage/storageAccounts/blobServices@2024-01-01' = {
  parent: st
  name: 'default'
  properties: {
    deleteRetentionPolicy: { enabled: true, days: 1 }
    containerDeleteRetentionPolicy: { enabled: true, days: 1 }
    isVersioningEnabled: false
    changeFeed: { enabled: false }
  }
}

resource inC 'Microsoft.Storage/storageAccounts/blobServices/containers@2024-01-01' = {
  parent: blobs
  name: inputContainer
  properties: { publicAccess: 'None' }
}

resource outC 'Microsoft.Storage/storageAccounts/blobServices/containers@2024-01-01' = {
  parent: blobs
  name: outputContainer
  properties: { publicAccess: 'None' }
}

// Safety net: files are removed N days after their last write even if nobody deletes them.
resource lifecycle 'Microsoft.Storage/storageAccounts/managementPolicies@2024-01-01' = {
  parent: st
  name: 'default'
  properties: {
    policy: {
      rules: [
        {
          name: 'input-expiry'
          enabled: true
          type: 'Lifecycle'
          definition: {
            filters: { blobTypes: ['blockBlob'], prefixMatch: ['${inputContainer}/'] }
            actions: { baseBlob: { delete: { daysAfterModificationGreaterThan: inputDeleteAfterDays } } }
          }
        }
        {
          name: 'output-expiry'
          enabled: true
          type: 'Lifecycle'
          definition: {
            filters: { blobTypes: ['blockBlob'], prefixMatch: ['${outputContainer}/'] }
            actions: { baseBlob: { delete: { daysAfterModificationGreaterThan: outputDeleteAfterDays } } }
          }
        }
      ]
    }
  }
}

resource ownerOnInput 'Microsoft.Authorization/roleAssignments@2022-04-01' = [for p in ownerPrincipalIds: {
  name: guid(inC.id, p, blobDataContributor)
  scope: inC
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', blobDataContributor)
    principalId: p
    principalType: 'User'
  }
}]

resource ownerOnOutput 'Microsoft.Authorization/roleAssignments@2022-04-01' = [for p in ownerPrincipalIds: {
  name: guid(outC.id, p, blobDataContributor)
  scope: outC
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', blobDataContributor)
    principalId: p
    principalType: 'User'
  }
}]

resource runnerReadsInput 'Microsoft.Authorization/roleAssignments@2022-04-01' = [for p in runnerPrincipalIds: {
  name: guid(inC.id, p, blobDataReader)
  scope: inC
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', blobDataReader)
    principalId: p
    principalType: 'ServicePrincipal'
  }
}]

resource runnerWritesOutput 'Microsoft.Authorization/roleAssignments@2022-04-01' = [for p in runnerPrincipalIds: {
  name: guid(outC.id, p, blobDataContributor)
  scope: outC
  properties: {
    roleDefinitionId: subscriptionResourceId('Microsoft.Authorization/roleDefinitions', blobDataContributor)
    principalId: p
    principalType: 'ServicePrincipal'
  }
}]

// The job's way in: a blob private endpoint in the platform VNet (snet-pe) with the private DNS zone group, so the job in
// cae-aron-<env> resolves the account to a private address. Created here, by the owner, who holds rights on both groups.
resource pe 'Microsoft.Network/privateEndpoints@2024-05-01' = if (!empty(privateEndpointSubnetId)) {
  name: 'pe-${storageName}-blob'
  location: location
  tags: allTags
  properties: {
    subnet: { id: privateEndpointSubnetId }
    privateLinkServiceConnections: [
      {
        name: 'blob'
        properties: { privateLinkServiceId: st.id, groupIds: ['blob'] }
      }
    ]
  }
}

resource peDns 'Microsoft.Network/privateEndpoints/privateDnsZoneGroups@2024-05-01' = if (!empty(privateEndpointSubnetId) && !empty(blobPrivateDnsZoneId)) {
  parent: pe
  name: 'default'
  properties: {
    privateDnsZoneConfigs: [
      { name: 'blob', properties: { privateDnsZoneId: blobPrivateDnsZoneId } }
    ]
  }
}

// Every blob read, write and delete, with the caller's identity and address, so "the credential files were only touched by
// the owner and the job" can be shown from the logs.
resource diagBlob 'Microsoft.Insights/diagnosticSettings@2021-05-01-preview' = {
  name: 'to-log-analytics'
  scope: blobs
  properties: {
    workspaceId: workspaceId
    logs: [{ categoryGroup: 'allLogs', enabled: true }]
    metrics: [{ category: 'Transaction', enabled: true }]
  }
}

output storageAccountName string = st.name
output inputContainerUrl string = '${st.properties.primaryEndpoints.blob}${inputContainer}'
output outputContainerUrl string = '${st.properties.primaryEndpoints.blob}${outputContainer}'
