from .keycloak import ResolutionError
from .logging_config import log


class DeliveryService:
    def __init__(self, repository, keycloak):
        self.repository = repository
        self.keycloak = keycloak

    async def process(self, event, retry_index):
        attempt_id = await self.repository.begin(event, retry_index)
        if attempt_id is None:
            log.info("Mensagem já processada")
            return
        try:
            # E-mail is checked only in memory. The simulated effect is the database commit below.
            await self.keycloak.resolve(str(event.payload.participantId))
        except ResolutionError as exc:
            if await self.repository.fail(event.messageId, attempt_id, str(exc), retry_index == 3):
                return
            log.warning("Tentativa de entrega falhou: %s", str(exc))
            raise
        await self.repository.complete(event.messageId, attempt_id)
        log.info("Entrega simulada concluída")

    async def mark_dead(self, message_id):
        await self.repository.mark_dead(message_id)
