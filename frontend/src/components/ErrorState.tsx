import { Alert, Button } from "@heroui/react";

export function ErrorState({
  title = "Algo deu errado",
  message = "Não foi possível carregar os dados.",
  onRetry,
}: {
  title?: string;
  message?: string;
  onRetry?: () => void;
}) {
  return (
    <Alert status="danger">
      <Alert.Indicator />
      <Alert.Content>
        <Alert.Title>{title}</Alert.Title>
        <Alert.Description>{message}</Alert.Description>
      </Alert.Content>
      {onRetry && (
        <Button size="sm" variant="secondary" onPress={onRetry}>
          Tentar de novo
        </Button>
      )}
    </Alert>
  );
}
