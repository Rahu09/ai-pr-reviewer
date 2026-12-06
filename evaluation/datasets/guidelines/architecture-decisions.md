# Architecture decisions: order-service-demo

Rule IDs are stable; see `engineering-guidelines.md` for the index of all rule files.

## ARC-01 Controllers contain no business logic
Controllers translate HTTP to method calls and back. Decisions about orders (state changes, totals, rules) live in the domain types or the service.

## ARC-02 Data is carried in records
DTOs and domain values are immutable records with validation in the compact constructor. No setters, no Lombok, no mutable DTOs.

## ARC-03 Depend on interfaces across layers
Services depend on the `OrderRepository` interface, never on `InMemoryOrderRepository` or another implementation, so storage can change without touching business code.

## ARC-04 Constructor injection only
Dependencies are `final` fields set through the constructor. No field injection (`@Autowired` on fields), no static mutable state and no hand-made singletons.
