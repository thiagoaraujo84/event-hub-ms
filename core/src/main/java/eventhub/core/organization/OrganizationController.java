package eventhub.core.organization;

import java.util.List;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import eventhub.core.web.CurrentUser;

@RestController
@RequestMapping("/api")
class OrganizationController {

    private final OrganizationRepository organizations;

    OrganizationController(OrganizationRepository organizations) {
        this.organizations = organizations;
    }

    @GetMapping("/me/organizations")
    List<OrganizationRepository.Organization> listMyOrganizations(Authentication authentication) {
        return organizations.findByMember(CurrentUser.from(authentication).id());
    }
}
