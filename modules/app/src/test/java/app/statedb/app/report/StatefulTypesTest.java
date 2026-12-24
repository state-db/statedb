package app.statedb.app.report;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.statedb.persistence.report.StatefulTypes;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class StatefulTypesTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "aws:aws_db_instance",
        "aws:aws_s3_bucket",
        "aws:aws_fsx_lustre_file_system",
        "aws:rds/instance:Instance",
        "aws:s3/bucketV2:BucketV2",
        "aws:fsx/ontapFileSystem:OntapFileSystem",
        "google:google_sql_database_instance",
        "gcp:storage/bucket:Bucket",
        "azurerm:azurerm_storage_account",
        "azure-native:dbforpostgresql:FlexibleServer",
        "azure-native:dbforpostgresql:Server",
        "kubernetes:kubernetes_persistent_volume_claim_v1",
        "kubernetes:core/v1:PersistentVolumeClaim",
        "kubernetes:core/v1:Namespace",
        "cloudflare:cloudflare_r2_bucket",
        "cloudflare:index/zone:Zone",
        "digitalocean:digitalocean_database_cluster",
        "digitalocean:index/volume:Volume",
      })
  void matchesStatefulTypes(String type) {
    assertTrue(StatefulTypes.matches(type), type);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "aws:aws_s3_bucket_policy",
        "aws:aws_db_instance_role_association",
        "aws:data.aws_db_instance",
        "aws:aws_sns_topic",
        "aws:s3/bucketPolicy:BucketPolicy",
        "aws:lambda/function:Function",
        "aws:sqs/queuePolicy:QueuePolicy",
        "kubernetes:apps/v1:Deployment",
        "aws_db_instance",
        "random:random_pet",
        // A Terraform name in a Pulumi-shaped token, and the reverse, are different types.
        "custom:index:aws_db_instance",
        "aws:rds/instance",
      })
  void leavesOtherTypesAlone(String type) {
    assertFalse(StatefulTypes.matches(type), type);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "aws-native:s3:Bucket",
        "aws-native:rds:DBInstance",
        "aws-native:dynamodb:Table",
        "aws:s3/directoryBucket:DirectoryBucket",
        "aws:rds/clusterInstance:ClusterInstance",
        "aws:rds/snapshot:Snapshot",
        "aws:cloudwatch/logGroup:LogGroup",
        "aws:aws_s3_directory_bucket",
        "aws:aws_rds_cluster_instance",
        "aws:aws_db_snapshot",
        "aws:aws_cloudwatch_log_group",
        "awscc:awscc_s3_bucket",
        "awscc:awscc_rds_db_instance",
        "azurerm:azurerm_postgresql_flexible_server_database",
        "azurerm:azurerm_mysql_flexible_database",
        "azurerm:azurerm_cosmosdb_sql_database",
        "azurerm:azurerm_storage_queue",
        "azure:storage/account:Account",
        "azure:postgresql/flexibleServer:FlexibleServer",
        "azure:postgresql/flexibleServerDatabase:FlexibleServerDatabase",
        "azure-native:dbforpostgresql:Database",
        "azure-native:documentdb:SqlResourceSqlDatabase",
        "azure-native:storage:Queue",
        "google:google_redis_cluster",
        "google:google_artifact_registry_repository",
        "gcp:alloydb/instance:Instance",
        "google-native:storage/v1:Bucket",
        "digitalocean:digitalocean_database_db",
        "digitalocean:index/databaseDb:DatabaseDb",
      })
  void matchesCloseRelativesOfListedTypes(String type) {
    assertTrue(StatefulTypes.matches(type), type);
  }
}
