/**
 * SPDX-FileCopyrightText: (c) 2024 Liferay, Inc. https://liferay.com
 * SPDX-License-Identifier: LGPL-2.1-or-later OR LicenseRef-Liferay-DXP-EULA-2.0.0-2023-06
 */

package com.liferay.object.service.test;

import com.liferay.arquillian.extension.junit.bridge.junit.Arquillian;
import com.liferay.object.constants.ObjectDefinitionConstants;
import com.liferay.object.deployer.ObjectDefinitionDeployer;
import com.liferay.object.field.builder.TextObjectFieldBuilder;
import com.liferay.object.model.ObjectDefinition;
import com.liferay.object.rest.manager.v1_0.ObjectRelationshipElementsParser;
import com.liferay.object.service.ObjectDefinitionLocalService;
import com.liferay.object.test.util.ObjectDefinitionTestUtil;
import com.liferay.petra.lang.SafeCloseable;
import com.liferay.portal.kernel.dao.db.DB;
import com.liferay.portal.kernel.dao.db.DBManagerUtil;
import com.liferay.portal.kernel.instance.PortalInstancePool;
import com.liferay.portal.kernel.model.Company;
import com.liferay.portal.kernel.model.User;
import com.liferay.portal.kernel.security.auth.CompanyThreadLocal;
import com.liferay.portal.kernel.security.permission.ResourceActionsUtil;
import com.liferay.portal.kernel.service.CompanyLocalService;
import com.liferay.portal.kernel.service.ResourceActionLocalService;
import com.liferay.portal.kernel.service.ServiceContext;
import com.liferay.portal.kernel.test.ReflectionTestUtil;
import com.liferay.portal.kernel.test.rule.AggregateTestRule;
import com.liferay.portal.kernel.test.rule.AssumeTestRule;
import com.liferay.portal.kernel.test.rule.DeleteAfterTestRun;
import com.liferay.portal.kernel.test.util.CompanyTestUtil;
import com.liferay.portal.kernel.test.util.RandomTestUtil;
import com.liferay.portal.kernel.test.util.TestPropsValues;
import com.liferay.portal.kernel.test.util.UserTestUtil;
import com.liferay.portal.kernel.util.PropsValues;
import com.liferay.portal.kernel.util.StringUtil;
import com.liferay.portal.service.impl.CompanyLocalServiceImpl;
import com.liferay.portal.test.log.LogCapture;
import com.liferay.portal.test.log.LogEntry;
import com.liferay.portal.test.log.LoggerTestUtil;
import com.liferay.portal.test.rule.Inject;
import com.liferay.portal.test.rule.LiferayIntegrationTestRule;
import com.liferay.portal.util.PortalInstances;

import jakarta.portlet.Portlet;

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;

/**
 * @author Carolina Barbosa
 */
@RunWith(Arquillian.class)
public class ObjectDefinitionLocalServiceDBPartitionTest {

	@ClassRule
	@Rule
	public static final AggregateTestRule aggregateTestRule =
		new AggregateTestRule(
			new AssumeTestRule("assume"), new LiferayIntegrationTestRule());

	public static void assume() {
		Assume.assumeTrue(PropsValues.DATABASE_PARTITION_ENABLED);

		DB db = DBManagerUtil.getDB();

		Assume.assumeTrue(db.isSupportsDBPartition());
	}

	@Test
	public void testAddDBPartitionCompany() throws Exception {
		Company company = CompanyTestUtil.addCompany();

		ObjectDefinition objectDefinition = _publishObjectDefinition(company);

		_companyLocalService.exportCompany(company.getCompanyId());

		_companyLocalService.deleteCompany(company);

		_assertServiceReferencesCount(0, objectDefinition);

		company = _companyLocalService.addDBPartitionCompany(
			company.getCompanyId(), null, null, null);

		try {
			_assertServiceReferencesCount(1, objectDefinition);
		}
		finally {
			_companyLocalService.deleteCompany(company);
		}
	}

	@Test
	public void testCopyDBPartitionCompany() throws Exception {
		Company company = CompanyTestUtil.addCompany();

		Company copiedCompany = null;

		try {
			ObjectDefinition objectDefinition = _publishObjectDefinition(
				company);

			copiedCompany = _copyDBPartitionCompany(company);

			ObjectDefinition copiedObjectDefinition = _fetchObjectDefinition(
				copiedCompany, objectDefinition);

			Assert.assertNotEquals(
				objectDefinition.getPortletId(),
				copiedObjectDefinition.getPortletId());

			_assertServiceReferencesCount(1, copiedObjectDefinition);

			// Remove the copy from this node and let the cluster
			// synchronization add it back, as on a node that did not copy it

			PortalInstances.removeCompany(copiedCompany.getCompanyId());

			_assertServiceReferencesCount(0, copiedObjectDefinition);

			ReflectionTestUtil.invoke(
				CompanyLocalServiceImpl.class, "_doSynchronizePortalInstances",
				new Class<?>[0]);

			_assertServiceReferencesCount(1, copiedObjectDefinition);
		}
		finally {
			if (copiedCompany != null) {
				_companyLocalService.deleteCompany(copiedCompany);
			}

			_companyLocalService.deleteCompany(company);
		}
	}

	@Test
	public void testCopyDBPartitionCompanyWhenObjectDefinitionDeployFails()
		throws Exception {

		Company company = CompanyTestUtil.addCompany();

		Company copiedCompany = null;

		ObjectDefinition objectDefinition1 = _publishObjectDefinition(company);
		ObjectDefinition objectDefinition2 = _publishObjectDefinition(company);

		AtomicBoolean fail = new AtomicBoolean();

		Bundle bundle = FrameworkUtil.getBundle(
			ObjectDefinitionLocalServiceDBPartitionTest.class);

		BundleContext bundleContext = bundle.getBundleContext();

		ServiceRegistration<ObjectDefinitionDeployer> serviceRegistration =
			bundleContext.registerService(
				ObjectDefinitionDeployer.class,
				objectDefinition -> {
					if (fail.get() &&
						(objectDefinition.getObjectDefinitionId() ==
							objectDefinition1.getObjectDefinitionId())) {

						throw new IllegalStateException();
					}

					return Collections.emptyList();
				},
				null);

		try (LogCapture logCapture = LoggerTestUtil.configureLog4JLogger(
				_CLASS_NAME_OBJECT_DEFINITION_LOCAL_SERVICE_IMPL,
				LoggerTestUtil.ERROR)) {

			fail.set(true);

			copiedCompany = _copyDBPartitionCompany(company);

			fail.set(false);

			List<LogEntry> logEntries = logCapture.getLogEntries();

			LogEntry logEntry = logEntries.get(0);

			Assert.assertEquals(
				"Unable to deploy object definition " +
					objectDefinition1.getObjectDefinitionId(),
				logEntry.getMessage());

			Assert.assertEquals(logEntries.toString(), 1, logEntries.size());

			ObjectDefinition copiedObjectDefinition1 = _fetchObjectDefinition(
				copiedCompany, objectDefinition1);

			_assertServiceReferencesCount(1, copiedObjectDefinition1);

			_assertServiceReferencesCount(
				1, _fetchObjectDefinition(copiedCompany, objectDefinition2));

			_companyLocalService.deleteCompany(copiedCompany);

			copiedCompany = null;

			_assertServiceReferencesCount(0, copiedObjectDefinition1);
		}
		finally {
			fail.set(false);

			serviceRegistration.unregister();

			if (copiedCompany != null) {
				_companyLocalService.deleteCompany(copiedCompany);
			}

			_companyLocalService.deleteCompany(company);
		}
	}

	@Test
	public void testDeleteCompany() throws Exception {
		Company company = CompanyTestUtil.addCompany();

		ObjectDefinition objectDefinition = _publishObjectDefinition(company);

		String filter = "(companyId=" + company.getCompanyId() + ")";

		String portletId = objectDefinition.getPortletId();

		int relatedObjectEntryResourcesCount = _getServiceReferencesCount(
			_CLASS_NAME_RELATED_OBJECT_ENTRY_RESOURCE_IMPL, null);

		boolean deleted = false;

		try {
			Assert.assertEquals(
				objectDefinition.getResourceName(),
				ResourceActionsUtil.getPortletRootModelResource(portletId));

			_assertServiceReferencesCount(1, objectDefinition);

			Assert.assertNotEquals(
				0,
				_getServiceReferencesCount(
					ObjectRelationshipElementsParser.class.getName(), filter));

			_companyLocalService.deleteCompany(company);

			deleted = true;

			Assert.assertNull(
				ResourceActionsUtil.getPortletRootModelResource(portletId));

			_assertServiceReferencesCount(0, objectDefinition);

			Assert.assertEquals(
				0,
				_getServiceReferencesCount(
					ObjectRelationshipElementsParser.class.getName(), filter));
			Assert.assertEquals(
				relatedObjectEntryResourcesCount,
				_getServiceReferencesCount(
					_CLASS_NAME_RELATED_OBJECT_ENTRY_RESOURCE_IMPL, null));
		}
		finally {
			if (!deleted) {
				_companyLocalService.deleteCompany(company);
			}
		}
	}

	@Test
	public void testGetClassName() throws Exception {
		ObjectDefinition objectDefinition1 = null;
		ObjectDefinition objectDefinition2 = null;

		try (SafeCloseable safeCloseable =
				CompanyThreadLocal.setCompanyIdWithSafeCloseable(
					TestPropsValues.getCompanyId())) {

			objectDefinition1 =
				ObjectDefinitionTestUtil.publishObjectDefinition();
		}

		try (SafeCloseable safeCloseable =
				CompanyThreadLocal.setCompanyIdWithSafeCloseable(
					PortalInstancePool.getDefaultCompanyId())) {

			User user = UserTestUtil.getAdminUser(
				PortalInstancePool.getDefaultCompanyId());

			objectDefinition2 =
				_objectDefinitionLocalService.addCustomObjectDefinition(
					null, user.getUserId(), 0, objectDefinition1.getClassName(),
					null, true, false, true, false, true, false, true, true,
					true, null, RandomTestUtil.randomLocaleStringMap(),
					objectDefinition1.getShortName(), null, null,
					RandomTestUtil.randomLocaleStringMap(), true,
					ObjectDefinitionConstants.SCOPE_COMPANY,
					ObjectDefinitionConstants.STORAGE_TYPE_DEFAULT,
					Collections.emptyList(),
					Collections.singletonList(
						new TextObjectFieldBuilder(
						).labelMap(
							RandomTestUtil.randomLocaleStringMap()
						).name(
							StringUtil.randomId()
						).build()),
					Collections.emptyList(), new ServiceContext());
		}

		Assert.assertNotEquals(
			objectDefinition1.getClassName(), objectDefinition2.getClassName());
	}

	@Test
	public void testPublishObjectDefinition() throws Exception {
		_objectDefinition = null;

		try (SafeCloseable safeCloseable =
				CompanyThreadLocal.setCompanyIdWithSafeCloseable(
					TestPropsValues.getCompanyId())) {

			_objectDefinition =
				ObjectDefinitionTestUtil.publishObjectDefinition(
					Collections.singletonList(
						new TextObjectFieldBuilder(
						).labelMap(
							RandomTestUtil.randomLocaleStringMap()
						).name(
							"a" + RandomTestUtil.randomString()
						).build()),
					ObjectDefinitionConstants.SCOPE_COMPANY,
					TestPropsValues.getUserId());
		}

		_assertResourceActionsCount(
			TestPropsValues.getCompanyId(), _objectDefinition, 4);
		_assertResourceActionsCount(
			PortalInstancePool.getDefaultCompanyId(), _objectDefinition, 0);
	}

	@Test
	public void testUndeployObjectDefinition() throws Exception {
		Company company = CompanyTestUtil.addCompany();

		ObjectDefinition objectDefinition = _publishObjectDefinition(company);

		_assertServiceReferencesCount(1, objectDefinition);

		try (SafeCloseable safeCloseable =
				CompanyThreadLocal.setCompanyIdWithSafeCloseable(
					PortalInstancePool.getDefaultCompanyId())) {

			_objectDefinitionLocalService.undeployObjectDefinition(
				objectDefinition);
		}

		_assertServiceReferencesCount(0, objectDefinition);

		_companyLocalService.deleteCompany(company);
	}

	@Test
	public void testUpdateClassNameWhenCompanyIsNotInPortalInstancePool()
		throws Exception {

		Company company = CompanyTestUtil.addCompany();

		try (SafeCloseable safeCloseable =
				CompanyThreadLocal.setCompanyIdWithSafeCloseable(
					company.getCompanyId())) {

			User user = UserTestUtil.getAdminUser(company.getCompanyId());

			ObjectDefinition objectDefinition =
				_objectDefinitionLocalService.addCustomObjectDefinition(
					null, user.getUserId(), 0, null, null, true, false, true,
					false, true, false, true, true, true, null,
					RandomTestUtil.randomLocaleStringMap(),
					"A" + RandomTestUtil.randomString(), null, null,
					RandomTestUtil.randomLocaleStringMap(), true,
					ObjectDefinitionConstants.SCOPE_COMPANY,
					ObjectDefinitionConstants.STORAGE_TYPE_DEFAULT,
					Collections.emptyList(),
					Collections.singletonList(
						new TextObjectFieldBuilder(
						).labelMap(
							RandomTestUtil.randomLocaleStringMap()
						).name(
							StringUtil.randomId()
						).build()),
					Collections.emptyList(), new ServiceContext());

			PortalInstancePool.remove(company.getCompanyId());

			ObjectDefinition updatedObjectDefinition =
				_objectDefinitionLocalService.updateClassName(
					objectDefinition.getObjectDefinitionId());

			Assert.assertNotEquals(
				objectDefinition.getClassName(),
				updatedObjectDefinition.getClassName());
		}
		finally {
			PortalInstancePool.add(company);

			_companyLocalService.deleteCompany(company);
		}
	}

	private void _assertResourceActionsCount(
		long companyId, ObjectDefinition objectDefinition,
		int resourceActionsCount) {

		try (SafeCloseable safeCloseable =
				CompanyThreadLocal.setCompanyIdWithSafeCloseable(companyId)) {

			Assert.assertEquals(
				resourceActionsCount,
				_resourceActionLocalService.getResourceActionsCount(
					objectDefinition.getClassName()));
		}
	}

	private void _assertServiceReferencesCount(
			int expectedCount, ObjectDefinition objectDefinition)
		throws Exception {

		Bundle bundle = FrameworkUtil.getBundle(
			ObjectDefinitionLocalServiceDBPartitionTest.class);

		BundleContext bundleContext = bundle.getBundleContext();

		Collection<ServiceReference<Portlet>> serviceReferences =
			bundleContext.getServiceReferences(
				Portlet.class,
				"(jakarta.portlet.name=" + objectDefinition.getPortletId() +
					")");

		Assert.assertEquals(
			serviceReferences.toString(), expectedCount,
			serviceReferences.size());
	}

	private Company _copyDBPartitionCompany(Company company) throws Exception {
		return _companyLocalService.copyDBPartitionCompany(
			company.getCompanyId(), null, RandomTestUtil.randomString(),
			StringUtil.toLowerCase(RandomTestUtil.randomString()),
			RandomTestUtil.randomString());
	}

	private ObjectDefinition _fetchObjectDefinition(
		Company company, ObjectDefinition objectDefinition) {

		try (SafeCloseable safeCloseable =
				CompanyThreadLocal.setCompanyIdWithSafeCloseable(
					company.getCompanyId())) {

			return _objectDefinitionLocalService.fetchObjectDefinition(
				objectDefinition.getObjectDefinitionId());
		}
	}

	private int _getServiceReferencesCount(String className, String filter)
		throws Exception {

		Bundle bundle = FrameworkUtil.getBundle(
			ObjectDefinitionLocalServiceDBPartitionTest.class);

		BundleContext bundleContext = bundle.getBundleContext();

		ServiceReference<?>[] serviceReferences =
			bundleContext.getServiceReferences(className, filter);

		if (serviceReferences == null) {
			return 0;
		}

		return serviceReferences.length;
	}

	private ObjectDefinition _publishObjectDefinition(Company company)
		throws Exception {

		try (SafeCloseable safeCloseable =
				CompanyThreadLocal.setCompanyIdWithSafeCloseable(
					company.getCompanyId())) {

			User user = UserTestUtil.getAdminUser(company.getCompanyId());

			return ObjectDefinitionTestUtil.publishObjectDefinition(
				Collections.singletonList(
					new TextObjectFieldBuilder(
					).labelMap(
						RandomTestUtil.randomLocaleStringMap()
					).name(
						"a" + RandomTestUtil.randomString()
					).build()),
				ObjectDefinitionConstants.SCOPE_COMPANY, user.getUserId());
		}
	}

	private static final String
		_CLASS_NAME_OBJECT_DEFINITION_LOCAL_SERVICE_IMPL =
			"com.liferay.object.service.impl.ObjectDefinitionLocalServiceImpl";

	private static final String _CLASS_NAME_RELATED_OBJECT_ENTRY_RESOURCE_IMPL =
		"com.liferay.object.rest.internal.resource.v1_0." +
			"RelatedObjectEntryResourceImpl";

	@Inject
	private CompanyLocalService _companyLocalService;

	@DeleteAfterTestRun
	private ObjectDefinition _objectDefinition;

	@Inject
	private ObjectDefinitionLocalService _objectDefinitionLocalService;

	@Inject
	private ResourceActionLocalService _resourceActionLocalService;

}