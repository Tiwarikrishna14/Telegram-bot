# Engineering Guidelines

## Existing Project
- This is an existing Java 21 and Spring Boot Telegram bot application.
- Inspect the existing implementation before making changes.
- Reuse existing services, repositories, DTOs, configurations, utilities and handlers wherever appropriate.
- Do not recreate working functionality.
- Maintain backward compatibility with the existing bot.
- Do not introduce unrelated features.

## Coding Standards
- Write clean, readable, maintainable Java code that refsembles the work of an experienced software engineer.
- Prefer straightforward implementation over unnecessary abstractions.
- Avoid redundant null checks, repeated validations and defensive checks without a valid reason.
- Validate external input at the appropriate application boundary.
- Do not repeat validations across controllers, services and repositories.
- Preserve necessary authorization, security, concurrency and business validations.
- Avoid unnecessary wrappers, helper methods, interfaces, factories and utility classes.
- Do not create an interface for every service unless multiple implementations or a meaningful abstraction are required.
- Use meaningful variable, method and class names.
- Keep methods focused without unnecessarily splitting simple logic into multiple methods.
- Avoid excessive logging and repetitive try-catch blocks.
- Use existing centralized exception handling.
- Do not silently swallow exceptions.
- Avoid unnecessary Optional usage, nested conditionals and complicated Stream operations.
- Prefer simple Java constructs when they improve readability.
- Use constructor injection.
- Follow existing project conventions.

## Comments and Documentation
- Do not add comments explaining obvious Java code.
- Avoid generic, verbose or repetitive AI-style documentation.
- Add comments only when business rules or technical decisions require explanation.
- Do not add generated-by-AI markers.
- Keep documentation practical and concise.

## Architecture
- Prefer composition over inheritance.
- Apply design patterns only where they solve an actual problem.
- Use Strategy and Registry patterns for feature execution.
- Use Adapter pattern for Telegram communication where appropriate.
- Keep bot management, feature execution and Telegram transport responsibilities separate.
- Start with a modular monolith. Do not introduce microservices unnecessarily.

## Database
- Use PostgreSQL, Spring Data JPA and Flyway.
- Inspect existing entities and migrations before changing the schema.
- Never modify an already applied Flyway migration.
- Create new versioned migrations.
- Preserve existing data.
- Use proper foreign keys, unique constraints and indexes.
- Enforce bot-level data isolation.
- Do not use Hibernate automatic schema updates as a replacement for migrations.

## Verification
- Follow existing formatting and Spotless configuration.
- Compile the project after each phase.
- Run relevant tests.
- Do not claim successful execution when verification was not possible.
- Report actual blockers and unresolved issues.

## Scope
- Do not integrate GPT APIs, payments, subscriptions or TDLib unless explicitly requested.
- Implement only the requested phase.
- Do not automatically start the next phase.
