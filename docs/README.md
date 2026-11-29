# BrainFeed docs

Start with the [main README](../README.md) for setup and day-to-day commands. These go deeper.

| Doc | What's in it | Read it when |
|---|---|---|
| [architecture.md](architecture.md) | Layers, Docker services and networks, backend package map, the path of a request, background jobs, frontend layout | You're new, or not sure where something lives |
| [api.md](api.md) | Every endpoint with request and response shapes | You're calling or changing an endpoint |
| [database.md](database.md) | Every table, migrations, pgAdmin and psql, test databases | You're changing the schema or looking at data |
| [testing.md](testing.md) | The kinds of tests, running one test, parallel runs, what CI checks | You're writing or running tests |
| [frontend.md](frontend.md) | Styling, how each screen behaves, adding a page or shadcn/ui component, the course checklist | You're working on the UI |
| [ai-features.md](ai-features.md) | Ollama and the model, summaries and quizzes, the queue and its limits, the topic review, prompt safety | You're touching anything that uses the LLM |
| [adding-a-feature.md](adding-a-feature.md) | A step-by-step checklist from migration to docs | You're building something new end to end |
| [StudyNotebook.md](StudyNotebook.md) | The Study notebook feature: files, data flow, manual test steps | You're working on the notebook or notes |
| [../SECURITY.md](../SECURITY.md) | Security requirements, how each is met, known gaps | Before any change to accounts, sessions, input handling or the database |
