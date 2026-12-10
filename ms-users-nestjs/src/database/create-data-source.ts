import { DataSource, type DataSourceOptions } from 'typeorm';

/**
 * TypeORM 1.x runs `migrationsRun` BEFORE `synchronize` inside
 * DataSource.initialize(), so on a fresh database migrations would execute
 * against missing tables. This factory initializes the data source first
 * (which synchronizes the schema) and only then runs pending migrations.
 */
export async function createDataSource(options: DataSourceOptions): Promise<DataSource> {
  const dataSource = new DataSource({ ...options, migrationsRun: false });
  await dataSource.initialize();
  try {
    await dataSource.runMigrations({ transaction: 'each' });
  } catch (error) {
    await dataSource.destroy();
    throw error;
  }
  return dataSource;
}
