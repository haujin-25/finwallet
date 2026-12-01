package finwallet_gateway;

import org.flywaydb.core.Flyway;

/** One-shot entry point for the isolated migration containers. */
public final class DatabaseMigration {

    private DatabaseMigration() {}

    public static void main(String[] args) {
        if (args.length != 1) {
            throw new IllegalArgumentException("Specify backend or gateway");
        }
        String location = switch (args[0]) {
            case "backend" -> "classpath:db/migration";
            case "gateway" -> "classpath:gateway/db/migration";
            default -> throw new IllegalArgumentException("Unknown migration target");
        };
        Flyway.configure()
                .dataSource(System.getenv("MIGRATION_DB_URL"), System.getenv("MIGRATION_USER"),
                        System.getenv("MIGRATION_PASSWORD"))
                .locations(location).load().migrate();
    }
}
